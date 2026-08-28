package xyz.hustlytasker.portal.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;

/**
 * F09 C1 {@code findScopedTask} (msg#17) — MỘT component dùng chung cho mọi đường ghi của Giai đoạn C/D
 * chạm vào một {@code Task} cụ thể (duyệt, yêu cầu sửa, bình luận, chấm sao), đúng vai trò
 * {@code GuestShareVersionResolver} của F08: một chỗ duy nhất định nghĩa "token này với tới task nào", để
 * luật không thể chặt ở đường ghi này mà lỏng ở đường ghi kia.
 *
 * <p><b>Mọi thất bại trả CÙNG một lỗi</b> ({@link ErrorCode#PORTAL_LINK_UNAVAILABLE}) — msg#18 nguyên văn
 * gộp "link invalid" và "deliverable no longer exists" thành một câu, nên taskId ngoài phạm vi và token
 * hỏng phải không phân biệt được, cùng nguyên tắc uniform failure mà B5/B7 đã dựng cho cổng.
 */
@Component
@RequiredArgsConstructor
public class PortalScopedTaskResolver {

    private final TaskRepository taskRepository;

    public Task resolve(ShareLinkScope scope, String taskId) {
        if (scope.workspaceIds().isEmpty() || scope.clientIds().isEmpty()) {
            throw unavailable();
        }
        return taskRepository.findByIdAndWorkspaceIdInAndClientIdIn(taskId, scope.workspaceIds(), scope.clientIds())
                .orElseThrow(PortalScopedTaskResolver::unavailable);
    }

    private static AppException unavailable() {
        return new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE);
    }
}
