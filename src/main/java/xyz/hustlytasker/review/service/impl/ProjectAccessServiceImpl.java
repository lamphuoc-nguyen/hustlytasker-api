package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.response.ProjectAccessResponse;
import xyz.hustlytasker.review.dto.response.ProjectAccessResponse.Answer;
import xyz.hustlytasker.review.dto.response.ProjectAccessResponse.Capability;
import xyz.hustlytasker.review.dto.response.ProjectAccessResponse.MemberAccess;
import xyz.hustlytasker.review.dto.response.ProjectAccessResponse.Verdict;
import xyz.hustlytasker.review.service.ProjectAccessService;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.ClientLinkLookup;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
import xyz.hustlytasker.task.util.TaskTransitionGuard.ManualMove;
import xyz.hustlytasker.task.util.TaskTransitionGuard.ManualPath;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * VX-R10. Every answer here comes from the guard that enforces it — {@link TaskTransitionGuard} for a status move,
 * {@link ReviewSendPolicy} for a send or a client link, the same role comparisons the endpoints run for the rest. A
 * second, prettier copy of those rules would make this screen the one thing it must never be: a permission check that
 * disagrees with the server.
 */
@Service
@RequiredArgsConstructor
public class ProjectAccessServiceImpl implements ProjectAccessService {

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final WorkspaceSettingsService workspaceSettingsService;
    private final ClientRepository clientRepository;
    private final TaskRepository taskRepository;
    private final TaskTransitionGuard taskTransitionGuard;
    private final ReviewSendPolicy reviewSendPolicy;
    // Spec v2 W4: the move answer runs the guard every manual move runs, so it needs what that guard is given — switch T4
    // and whether the task's client link works right now.
    private final AutomationSwitches automationSwitches;
    private final ClientLinkLookup clientLinkLookup;

    /** The task-level facts the move answer depends on, read once for the whole roster. */
    private record MoveContext(Task task, boolean editorsLocked, boolean clientLinkLive) {
    }

    @Override
    @Transactional(readOnly = true)
    public ProjectAccessResponse access(String callerUserId, String workspaceId, Integer clientId, String taskId) {
        // The roster and the workspace's review settings are both in the answer, so this stays an admin's tool —
        // the same bar as the project page it opens from.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // verifyAccess already found this caller's membership row, so the workspace is there; the same access error
        // covers the impossible case rather than minting a second answer for it.
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        String profileId = workspace.getProfileId();
        Client project = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        Task task = taskId == null || taskId.isBlank()
                ? null
                : loadTaskInProject(workspaceId, profileId, project, taskId);
        WorkspaceSettingsService.ReviewPolicy policy = workspaceSettingsService.reviewPolicy(workspaceId);
        boolean sentBefore = task != null && reviewSendPolicy.hasBeenSentToClient(task);
        MoveContext move = task == null ? null : new MoveContext(task, automationSwitches.t4(workspaceId),
                clientLinkLookup.hasLiveClientLink(workspaceId, task.getId()));

        Map<String, ProfileRole> agencyRoles = profileAccessRepository.findByProfileId(profileId).stream()
                .collect(Collectors.toMap(ProfileAccess::getUserId, ProfileAccess::getRole, (a, b) -> a));

        List<MemberAccess> members = workspaceMemberRepository.findByWorkspaceId(workspaceId).stream()
                .sorted(Comparator.comparingInt((WorkspaceMember m) -> m.getRole().ordinal())
                        .thenComparing(WorkspaceMember::getUserId))
                .map(member -> {
                    ProfileRole agencyRole = agencyRoles.get(member.getUserId());
                    return new MemberAccess(member.getUserId(), member.getRole().name(),
                            agencyRole == null ? null : agencyRole.name(),
                            answersFor(member, agencyRole, task, move));
                })
                .toList();

        return new ProjectAccessResponse(project.getId(), task == null ? null : task.getId(),
                task == null ? null : task.getTitle(), task == null ? null : task.getAssigneeId(),
                policy.extendedEditorPermissions(), policy.supervisorReviewEveryRound(), sentBefore, members);
    }

    /** The task must be in this workspace and in this project's own scope — a brand includes its ACTIVE campaigns. */
    private Task loadTaskInProject(String workspaceId, String profileId, Client project, String taskId) {
        Task task = taskRepository.findById(taskId)
                .filter(t -> workspaceId.equals(t.getWorkspaceId()))
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        List<Integer> scope = new ArrayList<>();
        scope.add(project.getId());
        if (project.getParentId() == null) {
            clientRepository.findByProfileIdAndParentIdAndStatus(profileId, project.getId(), "ACTIVE")
                    .forEach(child -> scope.add(child.getId()));
        }
        if (task.getClientId() == null || !scope.contains(task.getClientId())) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        return task;
    }

    private List<Answer> answersFor(WorkspaceMember member, ProfileRole agencyRole, Task task, MoveContext move) {
        WorkspaceRole role = member.getRole();
        boolean workspaceAdmin = role.isAtLeast(WorkspaceRole.ADMIN);
        boolean agencyAdmin = agencyRole != null && agencyRole.isAtLeast(ProfileRole.ADMIN);

        List<Answer> answers = new ArrayList<>();
        answers.add(new Answer(Capability.OPEN_PROJECT, verdict(workspaceAdmin),
                workspaceAdmin ? "WORKSPACE_ADMIN" : "WORKSPACE_ADMIN_REQUIRED"));
        answers.add(new Answer(Capability.EDIT_PROJECT, verdict(workspaceAdmin && agencyAdmin),
                !workspaceAdmin ? "WORKSPACE_ADMIN_REQUIRED"
                        : agencyAdmin ? "WORKSPACE_AND_AGENCY_ADMIN" : "AGENCY_ADMIN_REQUIRED"));
        answers.add(new Answer(Capability.CREATE_TASK, verdict(workspaceAdmin),
                workspaceAdmin ? "WORKSPACE_ADMIN" : "WORKSPACE_ADMIN_REQUIRED"));

        if (task == null) {
            answers.add(needsTask(Capability.MOVE_TASK));
            answers.add(needsTask(Capability.SEND_TO_CLIENT));
            answers.add(needsTask(Capability.CLIENT_LINK));
            return answers;
        }

        // Asked of the guard every manual move runs (menu, drag, bulk, MCP), twice: an ordinary status, then a client-facing
        // one. An editor who may do the first but not the second is the product's real shape, and saying so is the point of
        // the row. The guard sees what the real move would — T4, where the task is now (Quá hạn, with the client, closed)
        // and whether its client link is live — so the screen cannot say "allowed" to a move the server refuses.
        String internalRefusal = manualMoveRefusal(member.getUserId(), role, move, TaskStatusCatalog.IN_PROGRESS);
        // W3-A: probed with A6 — an admin's move into A5 is a send (it never needs a live link, only a finished cut), so the
        // client-round statuses that still need a live link by hand are A6/A7; for an editor any of the three is refused.
        String clientRefusal = manualMoveRefusal(member.getUserId(), role, move, TaskStatusCatalog.REVIEW_A6);
        String moveReason = internalRefusal != null ? internalRefusal
                : clientRefusal == null ? "ANY_STATUS"
                : workspaceAdmin ? REASON_CLIENT_VIA_SEND
                : "ASSIGNEE_INTERNAL_ONLY";
        answers.add(new Answer(Capability.MOVE_TASK, verdict(internalRefusal == null), moveReason));

        ReviewSendPolicy.SendVerdict send = reviewSendPolicy.sendVerdict(member.getUserId(), workspaceAdmin, task);
        answers.add(new Answer(Capability.SEND_TO_CLIENT, verdict(send.isAllowed()), send.name()));
        boolean mayLink = reviewSendPolicy.mayRevealClientLink(member.getUserId(), workspaceAdmin, task);
        // Denied a send but shown the link: the task has already been with the client, so the link is out there.
        answers.add(new Answer(Capability.CLIENT_LINK, verdict(mayLink),
                send.isAllowed() || !mayLink ? send.name() : "ALREADY_SENT"));
        return answers;
    }

    /** {@code TaskTransitionGuard} refused a manual move into the client group: no live link, send it instead (1544). */
    static final String REASON_CLIENT_VIA_SEND = "CLIENT_STATUSES_VIA_SEND";

    /** The guard's refusal of this person's manual move to {@code newStatus}, as a reason key; {@code null} = allowed. */
    private String manualMoveRefusal(String userId, WorkspaceRole role, MoveContext move, String newStatus) {
        boolean admin = role.isAtLeast(WorkspaceRole.ADMIN);
        try {
            taskTransitionGuard.ensureManualMoveAllowed(new ManualMove(userId, role, move.task(), newStatus,
                    !admin && move.editorsLocked(), ManualPath.SINGLE, move.clientLinkLive()));
            return null;
        } catch (AppException denied) {
            return switch (denied.getErrorCode()) {
                case TASK_NOT_ASSIGNEE -> "NOT_ASSIGNEE";
                case TASK_STATUS_LOCKED_FOR_EDITORS -> "LOCKED_FOR_EDITORS";
                case TASK_OVERDUE_MANAGER_DECIDES -> "OVERDUE_MANAGER_DECIDES";
                // The task is closed or with the client: from there only an admin moves it.
                case TASK_ADMIN_ONLY_STATUS -> "ADMIN_ONLY_FROM_HERE";
                case TASK_CLIENT_REVIEW_SEND_REQUIRED -> REASON_CLIENT_VIA_SEND;
                default -> denied.getErrorCode().name();
            };
        }
    }

    private static Answer needsTask(Capability capability) {
        return new Answer(capability, Verdict.NEEDS_TASK, "NEEDS_TASK");
    }

    private static Verdict verdict(boolean allowed) {
        return allowed ? Verdict.ALLOWED : Verdict.DENIED;
    }
}
