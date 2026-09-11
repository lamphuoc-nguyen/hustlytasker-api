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

    public static AssetStatusResponse fromEntity(ReviewAsset asset) {
        return AssetStatusResponse.builder()
                .id(asset.getId())
                .statusId(asset.getStatusId())
                .rowVersion(asset.getRowVersion())
                .build();
    }
}
