package xyz.hustlytasker.hq.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.hq.dto.request.HqCommentRequest;
import xyz.hustlytasker.hq.dto.request.InitiateHqFileRequest;
import xyz.hustlytasker.hq.dto.request.SaveHqDocumentRequest;
import xyz.hustlytasker.hq.dto.response.HqActivityResponse;
import xyz.hustlytasker.hq.dto.response.HqAnnounceResponse;
import xyz.hustlytasker.hq.dto.response.HqCommentResponse;
import xyz.hustlytasker.hq.dto.response.HqDocumentSavedResponse;
import xyz.hustlytasker.hq.dto.response.HqBoardFileResponse;
import xyz.hustlytasker.hq.dto.response.HqFileResponse;
import xyz.hustlytasker.hq.dto.response.HqFileUploadResponse;
import xyz.hustlytasker.hq.dto.response.HqItemDetailResponse;
import xyz.hustlytasker.hq.dto.response.HqStageResponse;
import xyz.hustlytasker.hq.entity.HqActivityKind;
import xyz.hustlytasker.hq.entity.HqBoard;
import xyz.hustlytasker.hq.entity.HqItem;
import xyz.hustlytasker.hq.entity.HqItemActivity;
import xyz.hustlytasker.hq.entity.HqItemComment;
import xyz.hustlytasker.hq.entity.HqItemFile;
import xyz.hustlytasker.hq.repository.HqItemActivityRepository;
import xyz.hustlytasker.hq.repository.HqItemCommentRepository;
import xyz.hustlytasker.hq.repository.HqItemFileRepository;
import xyz.hustlytasker.hq.repository.HqItemRepository;
import xyz.hustlytasker.hq.repository.HqStageRepository;
import xyz.hustlytasker.hq.service.HqItemService;
import xyz.hustlytasker.hq.service.impl.HqSupport.Caller;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.CreateNotificationParams;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.user.entity.User;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static xyz.hustlytasker.hq.service.impl.HqSupport.displayName;
import static xyz.hustlytasker.hq.service.impl.HqSupport.person;
import static xyz.hustlytasker.hq.service.impl.HqSupport.requireEditor;
import static xyz.hustlytasker.hq.service.impl.HqSupport.toItem;

@Slf4j
@Service
@RequiredArgsConstructor
public class HqItemServiceImpl implements HqItemService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    static final long MAX_FILE_BYTES = 200L * 1024 * 1024;
    static final int MAX_FILES_PER_ITEM = 50;
    static final int MAX_COMMENTS_PER_ITEM = 500;
    private static final int HISTORY_LIMIT = 100;
    private static final Duration PUT_TTL = Duration.ofHours(1);
    private static final Duration GET_TTL = Duration.ofMinutes(10);
    private static final String READY = "READY";
    private static final String FAILED = "FAILED";
    private static final String FALLBACK_CONTENT_TYPE = "application/octet-stream";

    private final HqSupport support;
    private final HqItemRepository itemRepository;
    private final HqStageRepository stageRepository;
    private final HqItemCommentRepository commentRepository;
    private final HqItemActivityRepository activityRepository;
    private final HqItemFileRepository fileRepository;
    private final NotificationActionsService notificationActionsService;
    private final QuotaService quotaService;
    private final PlatformTransactionManager transactionManager;
    private final R2Storage r2Storage;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public HqItemDetailResponse detail(String callerUserId, String profileId, String itemId) {
        Caller caller = support.team(callerUserId, profileId);
        HqItem item = support.loadItem(caller, profileId, itemId);
        HqBoard board = support.loadBoard(caller, profileId, item.getBoardId());
        Map<String, User> people = support.people(Stream.of(item.getAssigneeId(), item.getCreatedById(),
                item.getDocumentUpdatedById(), item.getAnnouncedById()).toList());
        return new HqItemDetailResponse(
                toItem(item, people, caller),
                new HqItemDetailResponse.Board(board.getId(), board.getName()),
                stageRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, board.getId()).stream()
                        .map(s -> new HqStageResponse(s.getId(), s.getName(), s.getSortOrder())).toList(),
                item.getDocument(),
                item.getDocumentVersion(),
                item.getDocumentUpdatedAt(),
                person(item.getDocumentUpdatedById(), people),
                item.getAnnouncedAt(),
                person(item.getAnnouncedById(), people),
                unannounced(item),
                (int) commentRepository.countByProfileIdAndItemId(profileId, itemId),
                (int) fileRepository.countByProfileIdAndItemIdAndStatus(profileId, itemId, READY));
    }

    @Override
    @Transactional
    public HqDocumentSavedResponse saveDocument(String callerUserId, String profileId, String itemId,
                                                SaveHqDocumentRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        support.loadItem(caller, profileId, itemId);
        LocalDateTime now = LocalDateTime.now(clock);
        // Stored as sent; every reader sanitizes it before showing (the same rule as task notes).
        String document = request.html().isBlank() ? null : request.html();
        if (itemRepository.casSaveDocument(itemId, profileId, request.baseVersion(), document, callerUserId, now) == 0) {
            throw new AppException(ErrorCode.HQ_DOCUMENT_CONFLICT);
        }
        support.recordDocumentEdit(profileId, itemId, callerUserId, now);
        HqItem saved = support.loadItem(caller, profileId, itemId);
        return new HqDocumentSavedResponse(saved.getDocumentVersion(), saved.getDocumentUpdatedAt(), unannounced(saved));
    }

    @Override
    @Transactional
    public HqAnnounceResponse announce(String callerUserId, String profileId, String itemId) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqItem item = support.loadItem(caller, profileId, itemId);
        if (!unannounced(item)) {
            throw new AppException(ErrorCode.HQ_NOTHING_TO_ANNOUNCE);
        }
        HqBoard board = support.loadBoard(caller, profileId, item.getBoardId());
        LocalDateTime now = LocalDateTime.now(clock);
        item.setAnnouncedAt(now);
        item.setAnnouncedById(callerUserId);
        itemRepository.saveAndFlush(item);
        support.record(profileId, itemId, callerUserId, HqActivityKind.ANNOUNCED, null);

        // The people involved, still on the team, never the announcer themself.
        Set<String> recipients = new LinkedHashSet<>();
        Stream.of(item.getAssigneeId(), item.getCreatedById(), board.getCreatedById())
                .filter(Objects::nonNull).forEach(recipients::add);
        commentRepository.findByProfileIdAndItemIdOrderByCreatedAtAsc(profileId, itemId).stream()
                .map(HqItemComment::getAuthorId).filter(Objects::nonNull).forEach(recipients::add);
        recipients.remove(callerUserId);
        // VX-R14: the notice carries the item's title and the board's name, so it goes only to people who could
        // open that board — someone dropped from a members-only board stops hearing about it.
        List<String> notify = recipients.stream()
                .filter(id -> support.onTeam(profileId, id))
                .filter(id -> support.canOpen(profileId, id, board))
                .toList();
        if (!notify.isEmpty()) {
            User actor = support.people(List.of(callerUserId)).get(callerUserId);
            String who = actor == null ? "A teammate" : displayName(actor);
            notificationActionsService.createBulkInternal(notify, new CreateNotificationParams(
                    null, NotificationType.HQ_ITEM_UPDATED,
                    who + " updated “" + item.getTitle() + "”",
                    board.getName() + " · HQ",
                    callerUserId, null, metadata(profileId, board.getId(), itemId)));
        }
        AUDIT_LOG.info("event=HQ_ITEM_ANNOUNCE userId={} profileId={} itemId={} notified={}",
                callerUserId, profileId, itemId, notify.size());
        return new HqAnnounceResponse(now, notify.size());
    }

    // ─── comments

    @Override
    @Transactional(readOnly = true)
    public List<HqCommentResponse> comments(String callerUserId, String profileId, String itemId) {
        Caller caller = support.team(callerUserId, profileId);
        support.loadItem(caller, profileId, itemId);
        List<HqItemComment> comments = commentRepository.findByProfileIdAndItemIdOrderByCreatedAtAsc(profileId, itemId);
        Map<String, User> people = support.people(comments.stream().map(HqItemComment::getAuthorId).toList());
        return comments.stream().map(c -> toComment(c, people, caller)).toList();
    }

    @Override
    @Transactional
    public HqCommentResponse addComment(String callerUserId, String profileId, String itemId, HqCommentRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        support.loadItem(caller, profileId, itemId);
        if (commentRepository.countByProfileIdAndItemId(profileId, itemId) >= MAX_COMMENTS_PER_ITEM) {
            throw new AppException(ErrorCode.HQ_LIMIT);
        }
        HqItemComment comment = commentRepository.saveAndFlush(HqItemComment.builder()
                .profileId(profileId).itemId(itemId).authorId(callerUserId).body(request.body().trim()).build());
        return toComment(comment, support.people(List.of(callerUserId)), caller);
    }

    @Override
    @Transactional
    public void deleteComment(String callerUserId, String profileId, String commentId) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqItemComment comment = commentRepository.findByIdAndProfileId(commentId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_COMMENT_NOT_FOUND));
        requireEditor(caller, comment.getAuthorId());
        commentRepository.delete(comment);
    }

    // ─── history

    @Override
    @Transactional(readOnly = true)
    public List<HqActivityResponse> history(String callerUserId, String profileId, String itemId) {
        Caller caller = support.team(callerUserId, profileId);
        support.loadItem(caller, profileId, itemId);
        List<HqItemActivity> lines = activityRepository.findByProfileIdAndItemIdOrderByCreatedAtDesc(
                profileId, itemId, PageRequest.of(0, HISTORY_LIMIT));
        Map<String, User> people = support.people(lines.stream().map(HqItemActivity::getActorId).toList());
        return lines.stream()
                .map(a -> new HqActivityResponse(a.getId(), a.getKind(), a.getDetail(), person(a.getActorId(), people),
                        a.getCreatedAt()))
                .toList();
    }

    // ─── files

    @Override
    @Transactional(readOnly = true)
    public List<HqFileResponse> files(String callerUserId, String profileId, String itemId) {
        Caller caller = support.team(callerUserId, profileId);
        support.loadItem(caller, profileId, itemId);
        List<HqItemFile> files = fileRepository.findByProfileIdAndItemIdAndStatusOrderByCreatedAtDesc(profileId, itemId, READY);
        Map<String, User> people = support.people(files.stream().map(HqItemFile::getUploadedById).toList());
        return files.stream().map(f -> toFile(f, people, caller)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<HqBoardFileResponse> boardFiles(String callerUserId, String profileId, String boardId) {
        Caller caller = support.team(callerUserId, profileId);
        support.loadBoard(caller, profileId, boardId);
        Map<String, HqItem> items = itemRepository.findByProfileIdAndBoardIdOrderBySortOrderAscCreatedAtAsc(profileId, boardId)
                .stream().collect(Collectors.toMap(HqItem::getId, Function.identity()));
        if (items.isEmpty()) {
            return List.of();
        }
        List<HqItemFile> files = fileRepository.findByProfileIdAndItemIdInAndStatusOrderByCreatedAtDesc(
                profileId, items.keySet(), READY);
        Map<String, User> people = support.people(files.stream().map(HqItemFile::getUploadedById).toList());
        return files.stream()
                .map(f -> new HqBoardFileResponse(toFile(f, people, caller), f.getItemId(), items.get(f.getItemId()).getTitle()))
                .toList();
    }

    @Override
    @Transactional
    public HqFileUploadResponse initiateFile(String callerUserId, String profileId, String itemId,
                                             InitiateHqFileRequest request) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        support.loadItem(caller, profileId, itemId);
        if (request.sizeBytes() > MAX_FILE_BYTES) {
            throw new AppException(ErrorCode.HQ_FILE_TOO_LARGE);
        }
        if (fileRepository.countByProfileIdAndItemIdAndStatus(profileId, itemId, READY) >= MAX_FILES_PER_ITEM) {
            throw new AppException(ErrorCode.HQ_LIMIT);
        }
        // HQ files count towards the agency's storage like review media (see HqStorageUsageAdapter).
        quotaService.assertCanStore(profileId, request.sizeBytes());
        String contentType = request.contentType() == null || request.contentType().isBlank()
                ? FALLBACK_CONTENT_TYPE : request.contentType().trim();
        String fileName = request.fileName().trim();
        // The key is built here, never taken from the client, so a ticket can only ever write under this item.
        String key = "hq/" + profileId + "/" + itemId + "/" + UUID.randomUUID() + "/" + safeKeySegment(fileName);
        HqItemFile saved = fileRepository.saveAndFlush(HqItemFile.builder()
                .profileId(profileId).itemId(itemId).fileName(fileName).contentType(contentType)
                .sizeBytes(request.sizeBytes()).r2Key(key).uploadedById(callerUserId).build());
        return new HqFileUploadResponse(saved.getId(), r2Storage.presignPutObject(key, contentType, PUT_TTL),
                contentType, LocalDateTime.now(clock).plus(PUT_TTL));
    }

    /**
     * N83: the plan's storage is checked again with the object's REAL size (initiate only had the declared one, and a PENDING row
     * holds no room), under the quota's storage lock. Over the cap ⇒ the object is deleted and the row is FAILED.
     *
     * <p>Not {@code @Transactional}: a refusal here WRITES (the FAILED row, or the removed too-large row) and must still be
     * thrown, so the write commits in a {@link TransactionTemplate} first and the refusal is thrown after it. A
     * {@code noRollbackFor} would turn any other error from an inner transactional call into an {@code UnexpectedRollbackException}.
     */
    @Override
    public HqFileResponse completeFile(String callerUserId, String profileId, String fileId) {
        Completed done = new TransactionTemplate(transactionManager)
                .execute(status -> completeFileInTransaction(callerUserId, profileId, fileId));
        if (done.refusal() != null) {
            throw done.refusal();
        }
        return done.file();
    }

    private record Completed(HqFileResponse file, AppException refusal) {
    }

    private Completed completeFileInTransaction(String callerUserId, String profileId, String fileId) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        // Row lock first, quota lock after (QuotaService): a second complete of this file waits here and then sees READY.
        HqItemFile file = fileRepository.findByIdAndProfileIdForUpdate(fileId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_FILE_NOT_FOUND));
        if (!callerUserId.equals(file.getUploadedById())) {
            throw new AppException(ErrorCode.HQ_NOT_EDITOR);
        }
        if (FAILED.equals(file.getStatus())) {
            // The PUT ticket outlives the refusal (N104): a re-PUT must not bring a refused file back.
            throw new AppException(ErrorCode.HQ_FILE_NOT_UPLOADED);
        }
        if (!READY.equals(file.getStatus())) {
            R2Storage.StoredObject stored = r2Storage.headObject(file.getR2Key())
                    .orElseThrow(() -> new AppException(ErrorCode.HQ_FILE_NOT_UPLOADED));
            if (stored.sizeBytes() > MAX_FILE_BYTES) {
                deleteObjectQuietly(file);
                fileRepository.delete(file);
                return new Completed(null, new AppException(ErrorCode.HQ_FILE_TOO_LARGE));
            }
            try {
                quotaService.assertCanStore(profileId, stored.sizeBytes());
            } catch (AppException e) {
                deleteObjectQuietly(file);
                file.setStatus(FAILED);
                fileRepository.saveAndFlush(file);
                return new Completed(null, e);
            }
            // The real size, not the one declared at initiate — that's what storage counts.
            file.setSizeBytes(stored.sizeBytes());
            file.setStatus(READY);
            file = fileRepository.saveAndFlush(file);
            support.record(profileId, file.getItemId(), callerUserId, HqActivityKind.FILE_ADDED, file.getFileName());
        }
        return new Completed(toFile(file, support.people(List.of(callerUserId)), caller), null);
    }

    @Override
    @Transactional(readOnly = true)
    public String fileDownloadUrl(String callerUserId, String profileId, String fileId) {
        support.team(callerUserId, profileId);
        HqItemFile file = loadFile(profileId, fileId);
        if (!READY.equals(file.getStatus())) {
            throw new AppException(ErrorCode.HQ_FILE_NOT_FOUND);
        }
        return r2Storage.presignGetObject(file.getR2Key(), GET_TTL, file.getFileName());
    }

    @Override
    @Transactional
    public void deleteFile(String callerUserId, String profileId, String fileId) {
        Caller caller = support.teamWriting(callerUserId, profileId);
        HqItemFile file = loadFile(profileId, fileId);
        requireEditor(caller, file.getUploadedById());
        fileRepository.delete(file);
        fileRepository.flush();
        try {
            r2Storage.deleteObject(file.getR2Key());
        } catch (RuntimeException e) {
            // The row is gone (nothing lists or counts it); a leftover object is swept like any orphan.
            log.warn("hq.file.r2_delete_failed fileId={} key={}", fileId, file.getR2Key(), e);
        }
        if (READY.equals(file.getStatus())) {
            support.record(profileId, file.getItemId(), callerUserId, HqActivityKind.FILE_REMOVED, file.getFileName());
        }
    }

    // ─── helpers

    /** R2 refusing the delete (N77) must not hide the real error; the leftover object has no janitor yet (N104). */
    private void deleteObjectQuietly(HqItemFile file) {
        try {
            r2Storage.deleteObject(file.getR2Key());
        } catch (RuntimeException e) {
            log.warn("hq.file.r2_delete_failed fileId={} key={}", file.getId(), file.getR2Key(), e);
        }
    }

    private HqItemFile loadFile(String profileId, String fileId) {
        return fileRepository.findByIdAndProfileId(fileId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.HQ_FILE_NOT_FOUND));
    }

    /** Saved since the last "Notify team" — or saved and never announced. */
    private static boolean unannounced(HqItem item) {
        return item.getDocumentUpdatedAt() != null
                && (item.getAnnouncedAt() == null || item.getDocumentUpdatedAt().isAfter(item.getAnnouncedAt()));
    }

    private String metadata(String profileId, String boardId, String itemId) {
        Map<String, String> meta = new LinkedHashMap<>();
        meta.put("profileId", profileId);
        meta.put("hqBoardId", boardId);
        meta.put("hqItemId", itemId);
        return objectMapper.writeValueAsString(meta);
    }

    /** A file name made safe as one key segment (no slashes or control characters), never empty. */
    private static String safeKeySegment(String fileName) {
        String cleaned = fileName.replaceAll("[\\\\/\\p{Cntrl}]", "_").trim();
        if (cleaned.length() > 120) {
            cleaned = cleaned.substring(cleaned.length() - 120);
        }
        return cleaned.isEmpty() || cleaned.equals(".") || cleaned.equals("..") ? "file" : cleaned;
    }

    private static HqCommentResponse toComment(HqItemComment c, Map<String, User> people, Caller caller) {
        return new HqCommentResponse(c.getId(), person(c.getAuthorId(), people), c.getBody(), c.getCreatedAt(),
                caller.mayEdit(c.getAuthorId()));
    }

    private static HqFileResponse toFile(HqItemFile f, Map<String, User> people, Caller caller) {
        return new HqFileResponse(f.getId(), f.getFileName(), f.getContentType(), f.getSizeBytes(),
                person(f.getUploadedById(), people), f.getCreatedAt(), caller.mayEdit(f.getUploadedById()));
    }
}
