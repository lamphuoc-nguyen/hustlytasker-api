package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * F09 C5 — bình luận cấp Task hiển thị trên portal.
 *
 * <p><b>KHÔNG có {@code authorUserId}.</b> Danh tính nhân viên viết bình luận là chuyện nội bộ, cùng kỷ
 * luật với việc {@link PortalSnapshotResponse.PortalTask} không có {@code assigneeId} — khách chỉ cần biết
 * "đây là bình luận của đội ngũ" ({@code authorType}), không cần biết CỤ THỂ ai.
 */
@Builder
public record PortalCommentResponse(
        String id,
        String taskId,
        /** {@code STAFF} hoặc {@code CLIENT} — text tự do ở DB, xem javadoc {@code TaskComment}. */
        String authorType,
        /** Brand cụ thể đã viết, null nếu tác giả là nhân viên. */
        Integer clientId,
        String body,
        LocalDateTime createdAt,
        LocalDateTime editedAt,
        String parentId,
        /** emoji → số lượt thả. */
        Map<String, Long> reactions
) {
    @Builder
    public record Feed(List<PortalCommentResponse> comments) {
    }
}
