package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.review.dto.request.InitiateTaskProjectFileRequest;
import xyz.hustlytasker.review.dto.request.SaveTaskHandoffRequest;
import xyz.hustlytasker.review.dto.response.TaskProjectFileUploadResponse;
import xyz.hustlytasker.review.dto.response.TaskProjectFilesResponse;
import xyz.hustlytasker.review.entity.TaskHandoff;
import xyz.hustlytasker.review.entity.TaskProjectFile;
import xyz.hustlytasker.review.repository.TaskHandoffRepository;
import xyz.hustlytasker.review.repository.TaskProjectFileRepository;
import xyz.hustlytasker.review.service.TaskProjectFileService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** V61. See {@link TaskProjectFileService}. Mirrors HQ files ({@code HqItemServiceImpl}) for the upload itself. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskProjectFileServiceImpl implements TaskProjectFileService {

    /** A project file or a zip of a project folder. R2 takes up to 5 GB in one PUT; 2 GB keeps a backup reasonable. */
    static final long MAX_FILE_BYTES = 2L * 1024 * 1024 * 1024;
    /** Backups kept per task — past this the team deletes old ones first (nothing is dropped behind their back). */
    static final int MAX_FILES_PER_TASK = 20;
    /** The handoff zip streams through the API; a project file above this goes in the notes as "download it apart". */
    static final long MAX_PACKAGED_FILE_BYTES = 1024L * 1024 * 1024;

    private static final Duration PUT_TTL = Duration.ofHours(2);
    private static final Duration GET_TTL = Duration.ofMinutes(10);
    private static final String READY = "READY";
    private static final String FAILED = "FAILED";
    private static final String FALLBACK_CONTENT_TYPE = "application/octet-stream";
    private static final TypeReference<List<TaskProjectFilesResponse.Link>> LINKS_TYPE = new TypeReference<>() {
    };
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TaskAccessGuard taskAccessGuard;
    private final xyz.hustlytasker.task.util.StartGate startGate;
    private final WorkspaceRepository workspaceRepository;
    private final TaskProjectFileRepository fileRepository;
    private final TaskHandoffRepository handoffRepository;
    private final EntitlementsService entitlementsService;
    private final QuotaService quotaService;
    private final PlatformTransactionManager transactionManager;
    private final R2Storage r2Storage;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** Who's asking, about which task, in which agency. */
    private record Access(TaskAccessGuard.TaskContext ctx, String profileId, boolean canEdit) {
        String taskId() {
            return ctx.task().getId();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public TaskProjectFilesResponse overview(String callerUserId, String taskId) {
        return toResponse(read(callerUserId, taskId), callerUserId);
    }

    @Override
    @Transactional
    public TaskProjectFileUploadResponse initiate(String callerUserId, String taskId,
                                                  InitiateTaskProjectFileRequest request) {
        Access access = write(callerUserId, taskId);
        if (request.sizeBytes() > MAX_FILE_BYTES) {
            throw new AppException(ErrorCode.TASK_PROJECT_FILE_TOO_LARGE);
        }
        if (fileRepository.countByProfileIdAndTaskIdAndStatus(access.profileId(), taskId, READY) >= MAX_FILES_PER_TASK) {
            throw new AppException(ErrorCode.TASK_PROJECT_FILE_LIMIT);
        }
        quotaService.assertCanStore(access.profileId(), request.sizeBytes());
        String contentType = request.contentType() == null || request.contentType().isBlank()
                ? FALLBACK_CONTENT_TYPE : request.contentType().trim();
        String fileName = request.fileName().trim();
        // The key is built here, never taken from the client, so a ticket can only ever write under this task.
        String key = "project-files/" + access.profileId() + "/" + taskId + "/" + UUID.randomUUID() + "/"
                + safeKeySegment(fileName);
        TaskProjectFile saved = fileRepository.saveAndFlush(TaskProjectFile.builder()
                .taskId(taskId).profileId(access.profileId()).fileName(fileName).contentType(contentType)
                .sizeBytes(request.sizeBytes()).r2Key(key).uploadedById(callerUserId).build());
        return new TaskProjectFileUploadResponse(saved.getId(), r2Storage.presignPutObject(key, contentType, PUT_TTL),
                contentType, LocalDateTime.now(clock).plus(PUT_TTL));
    }

    /**
     * N83: the plan's storage is checked again with the object's REAL size (initiate only had the declared one, and a PENDING row
     * holds no room), under the quota's storage lock. Over the cap ⇒ the object is deleted and the row is FAILED (V106).
     *
     * <p>Not {@code @Transactional}: a refusal here WRITES (the FAILED row, or the removed too-large row) and must still be
     * thrown, so the write commits in a {@link TransactionTemplate} first and the refusal is thrown after it. A
     * {@code noRollbackFor} would turn any other error from an inner transactional call into an {@code UnexpectedRollbackException}.
     */
    @Override
    public TaskProjectFilesResponse complete(String callerUserId, String taskId, String fileId) {
        Completed done = new TransactionTemplate(transactionManager)
                .execute(status -> completeInTransaction(callerUserId, taskId, fileId));
        if (done.refusal() != null) {
            throw done.refusal();
        }
        return done.files();
    }

    private record Completed(TaskProjectFilesResponse files, AppException refusal) {
    }

    private Completed completeInTransaction(String callerUserId, String taskId, String fileId) {
        Access access = write(callerUserId, taskId);
        // Row lock first, quota lock after (QuotaService): a second complete of this file waits here and then sees READY.
        TaskProjectFile file = fileRepository.findByIdAndProfileIdAndTaskIdForUpdate(fileId, access.profileId(), access.taskId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_PROJECT_FILE_NOT_FOUND));
        if (!callerUserId.equals(file.getUploadedById())) {
            throw new AppException(ErrorCode.TASK_PROJECT_FILE_EDIT_DENIED);
        }
        if (FAILED.equals(file.getStatus())) {
            // The PUT ticket outlives the refusal (N104): a re-PUT must not bring a refused file back.
            throw new AppException(ErrorCode.TASK_PROJECT_FILE_NOT_UPLOADED);
        }
        if (!READY.equals(file.getStatus())) {
            R2Storage.StoredObject stored = r2Storage.headObject(file.getR2Key())
                    .orElseThrow(() -> new AppException(ErrorCode.TASK_PROJECT_FILE_NOT_UPLOADED));
            if (stored.sizeBytes() > MAX_FILE_BYTES) {
                deleteObjectQuietly(file);
                fileRepository.delete(file);
                return new Completed(null, new AppException(ErrorCode.TASK_PROJECT_FILE_TOO_LARGE));
            }
            try {
                quotaService.assertCanStore(access.profileId(), stored.sizeBytes());
            } catch (AppException e) {
                deleteObjectQuietly(file);
                file.setStatus(FAILED);
                fileRepository.saveAndFlush(file);
                return new Completed(null, e);
            }
            // The real size, not the one declared at initiate — that's what storage counts.
            file.setSizeBytes(stored.sizeBytes());
            file.setStatus(READY);
            fileRepository.saveAndFlush(file);
        }
        return new Completed(toResponse(access, callerUserId), null);
    }

    /** R2 refusing the delete (N77) must not hide the real error; the leftover object has no janitor yet (N104). */
    private void deleteObjectQuietly(TaskProjectFile file) {
        try {
            r2Storage.deleteObject(file.getR2Key());
        } catch (RuntimeException e) {
            log.warn("task.project_file.r2_delete_failed fileId={} key={}", file.getId(), file.getR2Key(), e);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public String downloadUrl(String callerUserId, String taskId, String fileId) {
        Access access = read(callerUserId, taskId);
        TaskProjectFile file = loadFile(access, fileId);
        if (!READY.equals(file.getStatus())) {
            throw new AppException(ErrorCode.TASK_PROJECT_FILE_NOT_FOUND);
        }
        return r2Storage.presignGetObject(file.getR2Key(), GET_TTL, file.getFileName());
    }

    @Override
    @Transactional
    public TaskProjectFilesResponse delete(String callerUserId, String taskId, String fileId) {
        Access access = write(callerUserId, taskId);
        TaskProjectFile file = loadFile(access, fileId);
        if (!access.ctx().isAdmin() && !callerUserId.equals(file.getUploadedById())) {
            throw new AppException(ErrorCode.TASK_PROJECT_FILE_EDIT_DENIED);
        }
        fileRepository.delete(file);
        fileRepository.flush();
        try {
            r2Storage.deleteObject(file.getR2Key());
        } catch (RuntimeException e) {
            // The row is gone (nothing lists or counts it); a leftover object is swept like any orphan.
            log.warn("task.project_file.r2_delete_failed fileId={} key={}", fileId, file.getR2Key(), e);
        }
        return toResponse(access, callerUserId);
    }

    @Override
    @Transactional
    public TaskProjectFilesResponse saveHandoff(String callerUserId, String taskId, SaveTaskHandoffRequest request) {
        Access access = write(callerUserId, taskId);
        List<TaskProjectFilesResponse.Link> links = request.links().stream()
                .map(l -> new TaskProjectFilesResponse.Link(
                        l.label() == null || l.label().isBlank() ? null : l.label().trim(), validUrl(l.url())))
                .toList();
        TaskHandoff handoff = handoffRepository.findByTaskIdAndProfileId(taskId, access.profileId())
                .orElseGet(() -> TaskHandoff.builder().taskId(taskId).profileId(access.profileId()).build());
        handoff.setNotes(request.notes().strip());
        handoff.setLinks(objectMapper.writeValueAsString(links));
        handoff.setUpdatedById(callerUserId);
        handoffRepository.saveAndFlush(handoff);
        return toResponse(access, callerUserId);
    }

    @Override
    @Transactional(readOnly = true)
    public String packageFileName(String callerUserId, String taskId) {
        Access access = read(callerUserId, taskId);
        return safeKeySegment(access.ctx().task().getTitle()) + " - handoff.zip";
    }

    @Override
    @Transactional(readOnly = true)
    public void writePackage(String callerUserId, String taskId, OutputStream out) {
        Access access = read(callerUserId, taskId);
        List<TaskProjectFile> files = readyFiles(access);
        TaskProjectFile current = files.isEmpty() ? null : files.getFirst();
        boolean fits = current != null && current.getSizeBytes() <= MAX_PACKAGED_FILE_BYTES;
        TaskHandoff handoff = handoffRepository.findByTaskIdAndProfileId(taskId, access.profileId()).orElse(null);

        StringBuilder notes = new StringBuilder();
        notes.append("Handoff — ").append(access.ctx().task().getTitle()).append("\n\n");
        if (current == null) {
            notes.append("No project file has been backed up for this task.\n");
        } else {
            notes.append("Project file: ").append(current.getFileName())
                    .append(" (uploaded ").append(current.getCreatedAt().format(STAMP)).append(" UTC)\n");
            if (!fits) {
                notes.append("It is larger than 1 GB, so it isn't in this zip — download it from the task's Project file tab.\n");
            }
        }
        List<TaskProjectFilesResponse.Link> links = handoff == null ? List.of() : parseLinks(handoff.getLinks());
        notes.append("\nLinked footage\n");
        if (links.isEmpty()) {
            notes.append("(none)\n");
        }
        for (TaskProjectFilesResponse.Link link : links) {
            notes.append("- ").append(link.label() == null ? "" : link.label() + ": ").append(link.url()).append('\n');
        }
        notes.append("\nNotes\n").append(handoff == null || handoff.getNotes().isBlank() ? "(none)" : handoff.getNotes())
                .append('\n');

        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            // Store, don't compress: a project zip is compressed already and this runs on a small VPS.
            zos.setLevel(Deflater.NO_COMPRESSION);
            zos.putNextEntry(new ZipEntry("HANDOFF.txt"));
            zos.write(notes.toString().getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            if (fits) {
                zos.putNextEntry(new ZipEntry(safeKeySegment(current.getFileName())));
                try (InputStream in = r2Storage.openObjectStream(current.getR2Key())) {
                    in.transferTo(zos);
                } finally {
                    zos.closeEntry();
                }
            }
        } catch (IOException e) {
            log.error("task.project_file.package_failed taskId={}", taskId, e);
            throw new AppException(ErrorCode.TASK_HANDOFF_PACKAGE_FAILED);
        }
    }

    // ─── helpers

    /** A member of the task's workspace (another workspace's task looks like a missing one). */
    private Access read(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext ctx = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        // Start gate (V107): the task's project files (list, upload, download, handoff) wait for its editor's Start.
        startGate.requireOpen(ctx, callerUserId);
        Workspace workspace = workspaceRepository.findById(ctx.task().getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        boolean canEdit = ctx.isAdmin() || callerUserId.equals(ctx.task().getAssigneeId());
        return new Access(ctx, workspace.getProfileId(), canEdit);
    }

    /** The same people who move a task along — its workspace's admins and whoever holds it — on a live plan. */
    private Access write(String callerUserId, String taskId) {
        Access access = read(callerUserId, taskId);
        if (!access.canEdit()) {
            throw new AppException(ErrorCode.TASK_PROJECT_FILE_EDIT_DENIED);
        }
        Workspace workspace = workspaceRepository.findById(access.ctx().task().getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        entitlementsService.assertWriteAllowed(access.profileId());
        return access;
    }

    private TaskProjectFile loadFile(Access access, String fileId) {
        return fileRepository.findByIdAndProfileIdAndTaskId(fileId, access.profileId(), access.taskId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_PROJECT_FILE_NOT_FOUND));
    }

    private List<TaskProjectFile> readyFiles(Access access) {
        return fileRepository.findByProfileIdAndTaskIdAndStatusOrderByCreatedAtDesc(access.profileId(), access.taskId(), READY);
    }

    private TaskProjectFilesResponse toResponse(Access access, String callerUserId) {
        List<TaskProjectFile> files = readyFiles(access);
        TaskHandoff handoff = handoffRepository.findByTaskIdAndProfileId(access.taskId(), access.profileId()).orElse(null);
        List<TaskProjectFilesResponse.File> rows = files.stream()
                .map(f -> new TaskProjectFilesResponse.File(f.getId(), f.getFileName(), f.getContentType(),
                        f.getSizeBytes(), f.getUploadedById(), f.getCreatedAt(), f == files.getFirst(),
                        access.canEdit() && (access.ctx().isAdmin() || callerUserId.equals(f.getUploadedById()))))
                .toList();
        return new TaskProjectFilesResponse(rows,
                handoff == null ? "" : handoff.getNotes(),
                handoff == null ? List.of() : parseLinks(handoff.getLinks()),
                handoff == null ? null : handoff.getUpdatedAt(),
                handoff == null ? null : handoff.getUpdatedById(),
                access.canEdit());
    }

    private List<TaskProjectFilesResponse.Link> parseLinks(String json) {
        try {
            return json == null || json.isBlank() ? List.of() : objectMapper.readValue(json, LINKS_TYPE);
        } catch (RuntimeException e) {
            log.warn("task.handoff.links_unreadable", e);
            return List.of();
        }
    }

    static String validUrl(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null && !uri.getHost().isBlank()) {
                return trimmed;
            }
        } catch (URISyntaxException e) {
            // Falls through to the same error as a wrong scheme.
        }
        throw new AppException(ErrorCode.TASK_HANDOFF_LINK_INVALID);
    }

    /** A file name made safe as one key segment or zip entry (no slashes or control characters), never empty. */
    static String safeKeySegment(String fileName) {
        String cleaned = fileName == null ? "" : fileName.replaceAll("[\\\\/\\p{Cntrl}\"]", "_").trim();
        if (cleaned.length() > 120) {
            cleaned = cleaned.substring(cleaned.length() - 120);
        }
        return cleaned.isEmpty() || cleaned.equals(".") || cleaned.equals("..") ? "file" : cleaned;
    }
}
