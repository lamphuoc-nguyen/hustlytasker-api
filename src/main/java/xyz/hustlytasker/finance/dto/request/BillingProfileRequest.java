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

    @Builder.Default
    private String currency = "$";

    @Builder.Default
    private Boolean isDefault = false;
}
