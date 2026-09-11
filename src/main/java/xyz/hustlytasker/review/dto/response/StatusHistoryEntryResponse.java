package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewActivity;

import java.time.LocalDateTime;

/**
 * RV C7 — một dòng lịch sử trạng thái của asset: dữ liệu thô của {@code ReviewActivity}. Người thao tác là
 * {@code actorUserId} (nhân viên) hoặc {@code guestName} (khách); cả hai null là hệ thống.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class StatusHistoryEntryResponse {

    private String id;
    private String type;
    private String versionId;
    private String actorUserId;
    private String guestName;
    private Object meta;
    private LocalDateTime createdAt;

    public static StatusHistoryEntryResponse fromEntity(ReviewActivity activity) {
        return StatusHistoryEntryResponse.builder()
                .id(activity.getId())
                .type(activity.getType())
                .versionId(activity.getVersionId())
                .actorUserId(activity.getActorUserId())
                .guestName(activity.getGuestName())
                .meta(activity.getMeta())
                .createdAt(activity.getCreatedAt())
                .build();
    }
}
