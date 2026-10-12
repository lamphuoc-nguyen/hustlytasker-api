package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TaskStatusHistoryResponse;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.service.TaskStatusHistoryService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class TaskStatusHistoryServiceImpl implements TaskStatusHistoryService {

    private final TaskAccessGuard taskAccessGuard;
    private final TaskStatusHistoryRepository historyRepository;
    private final UserRepository userRepository;

    @Override
    @Transactional(readOnly = true)
    public List<TaskStatusHistoryResponse> getStatusHistory(String callerUserId, String taskId) {
        // Same guard as GET /tasks/{id}: IDOR-generic 404, editor scope (own tasks + marketplace pool), LOCKED workspace.
        TaskAccessGuard.TaskContext ctx = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        return map(historyRepository.findByTaskIdOrderByCreatedAtAsc(taskId), ctx.isAdmin());
    }

    @Override
    @Transactional(readOnly = true)
    public List<TaskStatusHistoryResponse> getStatusHistoryForAsset(String callerUserId, String taskId, String assetId) {
        TaskAccessGuard.TaskContext ctx;
        try {
            ctx = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        } catch (AppException e) {
            // The cut was opened through the review module's own guard; the task's history is the task guard's call. Not
            // allowed to read the task = no task rows, never a failed player (a LOCKED workspace still refuses).
            if (e.getErrorCode() == ErrorCode.TASK_NOT_FOUND || e.getErrorCode() == ErrorCode.TASK_ACCESS_DENIED) {
                return List.of();
            }
            throw e;
        }
        return map(historyRepository.findForAsset(taskId, assetId), ctx.isAdmin());
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> staffNames(Collection<String> userIds) {
        List<String> ids = userIds == null ? List.of() : userIds.stream().filter(Objects::nonNull).distinct().toList();
        Map<String, String> names = new HashMap<>();
        if (ids.isEmpty()) {
            return names;
        }
        for (User user : userRepository.findAllById(ids)) {
            String name = displayName(user);
            if (name != null) {
                names.put(user.getId(), name);
            }
        }
        return names;
    }

    /** One mapping for every staff read of the history: names resolved in one query, the client's email for admins only. */
    private List<TaskStatusHistoryResponse> map(List<TaskStatusHistory> rows, boolean admin) {
        // Staff rows carry only a user id; name them in one query. No FK on the id (audit outlives accounts): a deleted
        // account simply stays unnamed.
        Map<String, String> names = staffNames(rows.stream()
                .filter(r -> r.getActorName() == null && r.getChangedByUserId() != null)
                .map(TaskStatusHistory::getChangedByUserId)
                .toList());

        return rows.stream().map(row -> {
            String name = row.getActorName();
            if (name == null && row.getChangedByUserId() != null) {
                name = names.get(row.getChangedByUserId());
            }
            // A client's email is personal data the editor doing the cut does not need; managers do (§14 "tên + email").
            String email = admin ? row.getActorEmail() : null;
            return TaskStatusHistoryResponse.of(row, name, email);
        }).toList();
    }

    private static String displayName(User user) {
        if (user == null) {
            return null;
        }
        return user.getNickname() != null && !user.getNickname().isBlank() ? user.getNickname() : user.getUsername();
    }
}
