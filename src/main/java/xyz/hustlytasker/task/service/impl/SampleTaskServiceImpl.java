package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.SampleTaskService;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.time.LocalDateTime;

/**
 * Written straight to the task tables (this module owns them) rather than through {@code TaskServiceImpl.createTask}:
 * example work must not notify or email anyone, and it starts in the statuses the example is about.
 */
@Service
@RequiredArgsConstructor
public class SampleTaskServiceImpl implements SampleTaskService {

    static final String BRIEF_DOCUMENT = """
            <h2>September campaign brief</h2>
            <p><strong>Goal:</strong> launch the autumn collection and drive sign-ups for the launch event.</p>
            <p><strong>Audience:</strong> 25–40, design-minded, following the brand on Instagram and YouTube.</p>
            <h3>Deliverables</h3>
            <ul>
            <li>Campaign main video — one master cut in three formats (16:9, 9:16, 1:1)</li>
            <li>Launch opening clips A and B — 15-second hooks to test against each other</li>
            <li>Client testimonial — 60 seconds, subtitled</li>
            </ul>
            <h3>Approval</h3>
            <p>Every cut goes to the client portal for review; the client approves or asks for changes on the frame.</p>
            """;

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final ProjectFolderRepository folderRepository;
    private final TaskRepository taskRepository;
    // Payroll period round A (§4.4): sample tasks are tasks too — born in the workspace's newest OPEN period, like every create path.
    private final xyz.hustlytasker.task.util.TaskPayrollPeriods taskPayrollPeriods;

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void seed(String callerUserId, String workspaceId, Integer campaignId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .getProfileId();
        LocalDateTime now = LocalDateTime.now();
        String production = folder(workspaceId, campaignId, "Production", 0, callerUserId, now);
        folder(workspaceId, campaignId, "Client revisions", 1, callerUserId, now);

        String assignee = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId).isPresent()
                ? callerUserId : null;
        String payrollPeriodId = taskPayrollPeriods.defaultFor(workspaceId);
        Sample[] samples = {
                new Sample("Campaign main video", TaskKind.PARENT, "Long form", TaskStatusCatalog.ASSIGNED, null,
                        "Main deliverable with three outputs: the 16:9 master, a 9:16 vertical cut and a 1:1 square cut. "
                                + "Upload each one on this task — they are reviewed together."),
                new Sample("Launch opening clip A", TaskKind.MEDIA, "Short form", TaskStatusCatalog.ASSIGNED, production,
                        "15-second opening hook, version A."),
                new Sample("Launch opening clip B", TaskKind.MEDIA, "Short form", TaskStatusCatalog.ASSIGNED, production,
                        "15-second opening hook, version B — tested against A."),
                new Sample("Client testimonial", TaskKind.MEDIA, "Long form", TaskStatusCatalog.IN_PROGRESS, null,
                        "60-second testimonial, subtitled. Raw interview footage goes in the task's raw footage link."),
                new Sample("September campaign brief", TaskKind.DOCUMENT, "Brief", TaskStatusCatalog.IN_PROGRESS, null,
                        null),
        };
        for (Sample s : samples) {
            Task.TaskBuilder task = Task.builder()
                    .title(s.title())
                    .kind(s.kind())
                    .type(s.type())
                    .clientId(campaignId)
                    .projectFolderId(s.folderId())
                    .workspaceId(workspaceId)
                    .profileId(profileId)
                    .payrollPeriodId(payrollPeriodId)
                    .notesEn(s.notes())
                    .assigneeId(assignee)
                    // C4: no assignee means waiting, whatever the example would show.
                    .status(assignee == null ? TaskStatusCatalog.WAITING_FOR_ASSIGN : s.status())
                    .isArchived(false)
                    .isPenalized(false)
                    .claimSource(ClaimSource.ADMIN)
                    .version(0);
            if (assignee != null) {
                task.claimedAt(now).assignedById(callerUserId);
            }
            if (s.kind() == TaskKind.DOCUMENT) {
                task.document(BRIEF_DOCUMENT).documentUpdatedAt(now).documentUpdatedById(callerUserId);
            }
            taskRepository.save(task.build());
        }
    }

    private String folder(String workspaceId, Integer clientId, String name, int order, String userId, LocalDateTime now) {
        return folderRepository.save(ProjectFolder.builder()
                .workspaceId(workspaceId)
                .clientId(clientId)
                .name(name)
                .sortOrder(order)
                .createdById(userId)
                .createdAt(now)
                .updatedAt(now)
                .build()).getId();
    }

    private record Sample(String title, TaskKind kind, String type, String status, String folderId, String notes) {
    }
}
