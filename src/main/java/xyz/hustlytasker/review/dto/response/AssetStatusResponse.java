package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewAsset;

/** RV C3 — status hiện tại của asset và {@code rowVersion} để gửi lại làm {@code expectedRowVersion}. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AssetStatusResponse {

    private String id;
    private String statusId;
    private Integer rowVersion;
    /**
     * VX-E06 — set when this approval was the last one a parent deliverable needed: SENT (it went to the client),
     * NEEDS_SENDER (all approved, but the caller may not send), OUTPUTS_PENDING. Null when the rule didn't apply.
     */
    private String parentAdvance;

    public static AssetStatusResponse fromEntity(ReviewAsset asset) {
        return AssetStatusResponse.builder()
                .id(asset.getId())
                .statusId(asset.getStatusId())
                .rowVersion(asset.getRowVersion())
                .build();
    }
}
