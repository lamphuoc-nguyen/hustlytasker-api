package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;

import java.time.LocalDateTime;

/**
 * Một yêu cầu khách đã gửi, như chính KHÁCH xem lại trên trang "Requests" của portal.
 *
 * <p>Cố ý KHÔNG có {@code reviewedById} (id nhân viên), {@code viaShareLinkId}, {@code profileId} hay các trường intake dài
 * (rawFootage/refs/script/notes…) — khách tự viết chúng, còn danh sách chỉ cần đủ để nhận ra yêu cầu và biết nó đang ở đâu.
 * {@code rejectionNote} THÌ có: đó là lời giải thích nhân viên để lại khi từ chối, và người cần đọc nó là khách.
 */
@Builder
public record PortalRequestSummaryResponse(
        String id,
        String title,
        String videoList,
        String desiredType,
        LocalDateTime desiredDeadline,
        Integer clientId,
        String workspaceId,
        ClientRequestStatus status,
        String rejectionNote,
        String taskId,
        LocalDateTime createdAt,
        LocalDateTime reviewedAt
) {
    public static PortalRequestSummaryResponse fromEntity(ClientTaskRequest r) {
        return PortalRequestSummaryResponse.builder()
                .id(r.getId())
                .title(r.getTitle())
                .videoList(r.getVideoList())
                .desiredType(r.getDesiredType())
                .desiredDeadline(r.getDesiredDeadline())
                .clientId(r.getClientId())
                .workspaceId(r.getWorkspaceId())
                .status(r.getStatus())
                .rejectionNote(r.getRejectionNote())
                .taskId(r.getTaskId())
                .createdAt(r.getCreatedAt())
                .reviewedAt(r.getReviewedAt())
                .build();
    }
}
