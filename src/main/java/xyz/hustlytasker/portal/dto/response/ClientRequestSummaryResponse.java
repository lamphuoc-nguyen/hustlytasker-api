package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;

import java.time.LocalDateTime;

/**
 * F10 msg#27-28 — một dòng trong {@code RequestsInbox}. Chỉ 9 trường cần để triage (duyệt/từ chối),
 * không phải toàn bộ 16 cột của {@link ClientTaskRequest} — các trường intake dài (rawFootage,
 * collectFile, bRoll, refs, submitFolder, script) không có ánh xạ 1-1 nào được sequence vẽ ra sang
 * {@code Task} lúc accept (xem checklist §Giai đoạn C, phát hiện khi build), nên bản đầu này không
 * hiển thị chúng ở tầng admin list — dựng từ {@code getFullText()} kiểu chi tiết là việc của một
 * lượt sau nếu cần.
 */
@Builder
public record ClientRequestSummaryResponse(
        String id,
        Integer clientId,
        String title,
        String videoList,
        String desiredType,
        LocalDateTime desiredDeadline,
        ClientRequestStatus status,
        String submittedVia,
        LocalDateTime createdAt
) {
    public static ClientRequestSummaryResponse fromEntity(ClientTaskRequest r) {
        return ClientRequestSummaryResponse.builder()
                .id(r.getId())
                .clientId(r.getClientId())
                .title(r.getTitle())
                .videoList(r.getVideoList())
                .desiredType(r.getDesiredType())
                .desiredDeadline(r.getDesiredDeadline())
                .status(r.getStatus())
                .submittedVia(r.getSubmittedVia())
                .createdAt(r.getCreatedAt())
                .build();
    }
}
