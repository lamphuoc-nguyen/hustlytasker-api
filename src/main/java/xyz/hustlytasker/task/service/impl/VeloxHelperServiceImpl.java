package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.availability.service.AvailabilityCheckerService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.AssigneeSuggestionResponse;
import xyz.hustlytasker.task.dto.response.LastTaskNoteResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.VeloxHelperService;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * AF F6 — xem {@link VeloxHelperService}.
 *
 * <p>Hệ cũ ({@code velox-helpers-actions.ts}) khớp client theo đường TÊN vì hệ cũ tạo lại client mỗi workspace/tháng; Java {@code Client}
 * thuộc profile nên {@code clientId} chính là danh tính xuyên tháng (AF-19). Hệ cũ quét MỌI workspace ACTIVE của profile; ở đây chỉ các
 * workspace caller là member (AF-5 — quyền workspace là tường minh). "Round-robin" của hệ cũ thật ra là "ít việc nhất", hoà theo thứ tự
 * DB; ở đây đặt đúng tên, hoà theo {@code userId}, và loại người mà {@code assignTask} sẽ từ chối (D-AF-27).
 */
@Service
@RequiredArgsConstructor
public class VeloxHelperServiceImpl implements VeloxHelperService {

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final TaskRepository taskRepository;
    private final UserRepository userRepository;
    private final AvailabilityCheckerService availabilityCheckerService;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public LastTaskNoteResponse lastTaskNote(String callerUserId, String workspaceId, Integer clientId) {
        Workspace workspace = requireVeloxAdmin(callerUserId, workspaceId);
        Client client = clientRepository.findByIdAndProfileId(clientId, workspace.getProfileId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_CLIENT_INVALID));

        List<String> readableWorkspaceIds = workspaceMemberRepository
                .findByUserIdInProfileWithWorkspaceStatus(callerUserId, workspace.getProfileId(), WorkspaceStatus.ACTIVE)
                .stream()
                .map(WorkspaceMember::getWorkspaceId)
                .toList();
        if (readableWorkspaceIds.isEmpty()) {
            return null;
        }
        List<Task> newest = taskRepository.findNotedTasksByWorkspaceIdInAndClientId(readableWorkspaceIds, client.getId(),
                PageRequest.of(0, 1));
        if (newest.isEmpty()) {
            return null;
        }
        Task source = newest.get(0);
        return LastTaskNoteResponse.builder()
                .note(source.getNotesVi())
                .sourceTaskId(source.getId())
                .sourceTitle(source.getTitle())
                .sourceWorkspaceId(source.getWorkspaceId())
                .sourceWorkspaceName(workspaceRepository.findById(source.getWorkspaceId()).map(Workspace::getName).orElse(null))
                .sourceClientName(client.getName())
                .sourceDate(source.getCreatedAt() == null ? null : source.getCreatedAt().toLocalDate().toString())
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public AssigneeSuggestionResponse suggestAssignee(String callerUserId, String workspaceId, String deadline,
                                                      String deadlineDate, Boolean deadlineAllDay, String deadlineTimeZone) {
        requireVeloxAdmin(callerUserId, workspaceId);
        xyz.hustlytasker.task.util.TaskDeadlines.Value due = xyz.hustlytasker.task.util.TaskDeadlines.parse(deadline,
                deadlineDate, deadlineAllDay, deadlineTimeZone, xyz.hustlytasker.task.util.TaskDeadlines.zoneOr(
                        userRepository.findById(callerUserId).map(User::getTimeZone).orElse(null),
                        xyz.hustlytasker.task.util.TaskDeadlines.ZONE));
        List<String> memberIds = workspaceMemberRepository
                .findByWorkspaceIdAndRoleIn(workspaceId, List.of(WorkspaceRole.MEMBER))
                .stream()
                .map(WorkspaceMember::getUserId)
                .toList();
        if (memberIds.isEmpty()) {
            return null;
        }

        // Cùng mốc thời gian assignTask dùng để hỏi lịch bận: deadline của task sắp tạo, không có thì bây giờ. Round A2 (Q6):
        // không còn lọc rank D — assignTask không còn guard đó.
        LocalDateTime at = xyz.hustlytasker.task.util.TaskDeadlines.availabilityTime(due, clock);
        List<User> candidates = userRepository.findAllById(memberIds).stream()
                .filter(user -> user.getRole() != UserRole.LOCKED)
                .filter(user -> availabilityCheckerService.isAvailable(workspaceId, user.getId(), at))
                .toList();
        if (candidates.isEmpty()) {
            return null;
        }

        Map<String, Long> openTasks = taskRepository
                .countOpenTasksByWorkspaceIdAndAssigneeIdIn(workspaceId,
                        candidates.stream().map(User::getId).toList(), TaskStatusCatalog.TERMINAL)
                .stream()
                .collect(Collectors.toMap(TaskRepository.AssigneeOpenTaskCount::getAssigneeId,
                        TaskRepository.AssigneeOpenTaskCount::getOpenTasks));
        User best = candidates.stream()
                .min(Comparator.comparingLong((User user) -> openTasks.getOrDefault(user.getId(), 0L))
                        .thenComparing(User::getId))
                .orElseThrow();
        return AssigneeSuggestionResponse.builder()
                .userId(best.getId())
                .username(best.getUsername())
                .displayName(best.getDisplayName())
                .avatarUrl(best.getAvatarUrl())
                .openTaskCount(openTasks.getOrDefault(best.getId(), 0L))
                .build();
    }

    private Workspace requireVeloxAdmin(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        entitlementsService.requireFeature(workspace.getProfileId(), "VELOX");
        return workspace;
    }
}
