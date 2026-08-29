package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.portal.entity.CommentVisibility;
import xyz.hustlytasker.portal.entity.TaskComment;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * F11 — bình luận cấp Task hiển thị cho NHÂN VIÊN (khác {@link PortalCommentResponse} của F09, vốn giấu
 * {@code authorUserId}/{@code visibility} vì khách không cần biết ai viết hay bình luận nào là nội bộ).
 * Staff cần cả hai: {@code visibility} để tự phân biệt INTERNAL/CLIENT trên UI, {@code authorUserId} vì đây
 * là giao tiếp nội bộ giữa đồng nghiệp, không phải giữa đội ngũ ẩn danh với khách.
 */
@Builder
public record StaffCommentResponse(
        String id,
        String taskId,
        String authorType,
        String authorUserId,
        Integer clientId,
        CommentVisibility visibility,
        String body,
        LocalDateTime createdAt,
        LocalDateTime editedAt,
        String parentId,
        /** emoji → số lượt thả. */
        Map<String, Long> reactions,
        String actionAssignedToId,
        String actionAssignedById,
        LocalDateTime actionAssignedAt,
        String actionResolvedById,
        LocalDateTime actionResolvedAt
) {
    public static StaffCommentResponse fromEntity(TaskComment c, Map<String, Long> reactions) {
        return StaffCommentResponse.builder()
                .id(c.getId())
                .taskId(c.getTaskId())
                .authorType(c.getAuthorType())
                .authorUserId(c.getAuthorUserId())
                .clientId(c.getClientId())
                .visibility(c.getVisibility())
                .body(c.getBody())
                .createdAt(c.getCreatedAt())
                .editedAt(c.getEditedAt())
                .parentId(c.getParentId())
                .reactions(reactions)
                .actionAssignedToId(c.getActionAssignedToId())
                .actionAssignedById(c.getActionAssignedById())
                .actionAssignedAt(c.getActionAssignedAt())
                .actionResolvedById(c.getActionResolvedById())
                .actionResolvedAt(c.getActionResolvedAt())
                .build();
    }
}
