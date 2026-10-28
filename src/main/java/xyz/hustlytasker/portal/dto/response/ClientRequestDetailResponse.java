package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;

import java.time.LocalDateTime;

/**
 * F10 — chi tiết MỘT yêu cầu cho sheet "Task request" của inbox admin. Bổ sung đúng các trường intake mà
 * {@link ClientRequestSummaryResponse} cố ý bỏ khỏi danh sách (rawFootage, collectFile, bRoll, refs, submitFolder,
 * script, notes) cùng dấu vết xử lý. Chỉ đọc — không ánh xạ gì sang {@code Task} (xem ghi chú accept()).
 *
 * <p>{@code viaShareLinkId} KHÔNG trả ra: là {@code text} không FK (javadoc entity), UI không cần nó.
 */
@Builder
public record ClientRequestDetailResponse(
        String id,
        Integer clientId,
        String title,
        String videoList,
        String desiredType,
        /** V103 — the deadline the client asked for: the due moment, ISO-8601 with Z. */
        java.time.Instant desiredDeadline,
        boolean desiredDeadlineAllDay,
        String desiredDeadlineTimeZone,
        ClientRequestStatus status,
        String submittedVia,
        LocalDateTime createdAt,
        String rawFootage,
        String collectFile,
        String bRoll,
        String refs,
        String submitFolder,
        String script,
        String notes,
        String reviewedById,
        LocalDateTime reviewedAt,
        String rejectionNote,
        String taskId
) {
    public static ClientRequestDetailResponse fromEntity(ClientTaskRequest r) {
        return ClientRequestDetailResponse.builder()
                .id(r.getId())
                .clientId(r.getClientId())
                .title(r.getTitle())
                .videoList(r.getVideoList())
                .desiredType(r.getDesiredType())
                .desiredDeadline(r.getDesiredDeadline() == null ? null
                        : r.getDesiredDeadline().toInstant(java.time.ZoneOffset.UTC))
                .desiredDeadlineAllDay(r.getDesiredDeadline() != null && Boolean.TRUE.equals(r.getDesiredDeadlineAllDay()))
                .desiredDeadlineTimeZone(r.getDesiredDeadline() == null ? null
                        : r.getDesiredDeadlineTimeZone() != null ? r.getDesiredDeadlineTimeZone() : "Asia/Ho_Chi_Minh")
                .status(r.getStatus())
                .submittedVia(r.getSubmittedVia())
                .createdAt(r.getCreatedAt())
                .rawFootage(r.getRawFootage())
                .collectFile(r.getCollectFile())
                .bRoll(r.getBRoll())
                .refs(r.getRefs())
                .submitFolder(r.getSubmitFolder())
                .script(r.getScript())
                .notes(r.getNotes())
                .reviewedById(r.getReviewedById())
                .reviewedAt(r.getReviewedAt())
                .rejectionNote(r.getRejectionNote())
                .taskId(r.getTaskId())
                .build();
    }
}
