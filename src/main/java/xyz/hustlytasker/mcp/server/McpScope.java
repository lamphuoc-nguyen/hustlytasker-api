package xyz.hustlytasker.mcp.server;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

/**
 * Rào profile (D-BG7-6, BG7-F1). Service Java suy profile từ WORKSPACE, không đọc profile của token — một user thuộc hai profile,
 * cầm token của A mà truyền id workspace/task của B thì service vẫn cho qua. Mọi tham số {@code workspaceId}/{@code taskId} của
 * tool phải qua đây TRƯỚC khi gọi service.
 *
 * <p>Sai profile ⇒ đúng mã lỗi service trả khi không có quyền ({@code WORKSPACE_ACCESS_DENIED} / {@code TASK_NOT_FOUND}), để
 * lượt gọi không nói ra được id đó có tồn tại ở profile khác hay không. Chỉ đọc repository để lấy {@code profileId}; quyền thật
 * vẫn do service kiểm.
 */
@Component
@RequiredArgsConstructor
public class McpScope {

    private final WorkspaceRepository workspaceRepository;
    private final TaskRepository taskRepository;

    public String requireWorkspace(McpCaller caller, String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()
                || !workspaceRepository.findById(workspaceId).map(Workspace::getProfileId)
                .filter(caller.profileId()::equals).isPresent()) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        return workspaceId;
    }

    public String requireTask(McpCaller caller, String taskId) {
        String workspaceId = taskId == null || taskId.isBlank() ? null
                : taskRepository.findById(taskId).map(Task::getWorkspaceId).orElse(null);
        if (workspaceId == null || !workspaceRepository.findById(workspaceId).map(Workspace::getProfileId)
                .filter(caller.profileId()::equals).isPresent()) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        return taskId;
    }
}
