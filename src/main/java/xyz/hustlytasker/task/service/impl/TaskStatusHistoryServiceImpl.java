package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.task.dto.response.TaskStatusHistoryResponse;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.service.TaskStatusHistoryService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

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
        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(taskId);

        // Staff rows carry only a user id; name them in one query. No FK on the id (audit outlives accounts): a deleted
        // account simply stays unnamed.
        List<String> userIds = rows.stream()
                .filter(r -> r.getActorName() == null && r.getChangedByUserId() != null)
                .map(TaskStatusHistory::getChangedByUserId)
                .distinct()
                .toList();
        Map<String, User> users = userIds.isEmpty() ? Map.of()
                : userRepository.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, Function.identity()));

        boolean admin = ctx.isAdmin();
        return rows.stream().map(row -> {
            String name = row.getActorName();
            if (name == null && row.getChangedByUserId() != null) {
                name = displayName(users.get(row.getChangedByUserId()));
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
