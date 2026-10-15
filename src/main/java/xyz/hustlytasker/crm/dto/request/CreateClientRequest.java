package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * F15 msg#10 {@code createClient(name, parentId, workspaceId)} — {@code workspaceId} KHÔNG nằm trong body,
 * lấy từ path (đúng khuôn {@code BillingProfileRequest} của F14: định danh scope luôn ở path, không lặp
 * lại trong body).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateClientRequest {

    @NotBlank(message = "name không được để trống")
    private String name;

    /** Null = client gốc (không phải sub-client). */
    private Integer parentId;

    /** VX-E01 — a brand's kind (root only; null = CLIENT). A campaign follows its brand, so it's ignored there. */
    private xyz.hustlytasker.client.entity.BrandKind brandKind;

    /**
     * VX-NAV-TIMELINE — the project's period, set at creation. Both null (the default) = automatic, i.e. described
     * by its tasks' deadlines. Giving only one of the two is refused, as is an end before the start.
     */
    private java.time.LocalDate startDate;

    private java.time.LocalDate endDate;

    /**
     * Video review R1 (V07) — the brand folder a NEW BRAND is filed in, set inside the create (a BrandFolder of the workspace's
     * profile, else 1412 and nothing is created). Null or blank = no folder. Ignored for a campaign/project ({@code parentId}
     * set): it follows its brand, as it always has.
     */
    private String brandFolderId;
}
