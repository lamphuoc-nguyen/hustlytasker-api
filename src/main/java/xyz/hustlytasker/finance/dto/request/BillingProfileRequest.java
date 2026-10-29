package xyz.hustlytasker.finance.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * F14 · body chung cho {@code createBillingProfile}/{@code updateBillingProfile} (D8 — không có sequence
 * coverage riêng cho hai action này, xem checklist §1 D8). {@code profileId} (Profile sở hữu) KHÔNG nằm
 * trong body — lấy từ path/{@code Workspace.profileId} đã resolve, đúng khuôn mọi write khác của module.
 *
 * <p>{@code notes} cố ý KHÔNG có mặt — {@code BillingProfile.notes} deliberately chưa map (§0/schema
 * facts: không code path nào đọc nó, kể cả {@code OpenPdfInvoiceRenderer}).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingProfileRequest {

    @NotBlank(message = "profileName không được để trống")
    private String profileName;

    @NotBlank(message = "beneficiaryName không được để trống")
    private String beneficiaryName;

    @NotBlank(message = "bankName không được để trống")
    private String bankName;

    @NotBlank(message = "accountNumber không được để trống")
    private String accountNumber;

    private String swiftCode;

    /** Undrawn trên class diagram nhưng ĐÃ đọc bởi {@code OpenPdfInvoiceRenderer} — xem checklist §0. */
    private String address;

    /**
     * Tuỳ chọn. KHÔNG khai mặc định ở đây (OPEN_ITEMS N70): Jackson 3 dựng body qua {@code @AllArgsConstructor} (tên
     * tham số) nên trường bị bỏ trống thành {@code null} bất kể {@code @Builder.Default}. Mặc định ({@code "$"} lúc tạo,
     * giữ giá trị cũ lúc sửa) chỉ nằm ở {@code BillingProfileServiceImpl}.
     */
    private String currency;

    /** Tuỳ chọn — xem {@link #currency}: mặc định {@code false} lúc tạo, giữ giá trị cũ lúc sửa, áp ở service. */
    private Boolean isDefault;
}
