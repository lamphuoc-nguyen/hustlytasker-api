package xyz.hustlytasker.portal.pdf;

import lombok.Builder;

/**
 * msg#11 {@code invoices (bank whitelist)} — <b>danh sách trắng</b> trên {@code Invoice.billingSnapshot},
 * không phải trả nguyên khối jsonb.
 *
 * <p><b>Vì sao whitelist chứ không pass-through:</b> {@code billingSnapshot} là ảnh chụp của
 * {@code BillingProfile} (V1:481), bảng đó có 13 cột và khách chỉ được thấy 6. Bốn cột phải chặn:
 * {@code notes} (ghi chú nội bộ về tài khoản), {@code profileName} (nhãn nội bộ để nhân viên chọn hồ sơ
 * thanh toán), {@code profileId} và {@code isDefault} (cấu trúc nội bộ), cộng hai mốc thời gian. Trả
 * nguyên khối JSON là để lộ cả bốn.
 *
 * <p>Sáu trường ở đây <b>đối chiếu 1:1 với khối PAYMENT INFORMATION trên hoá đơn PDF thật</b> gửi cho
 * khách (Beneficiary / Bank / Account No / SWIFT-BIC / Bank Address) cộng {@code currency}. Không bịa
 * thêm trường nào, không bớt trường nào khách cần để chuyển tiền.
 *
 * <p>F14 Giai đoạn C (2026-09-01): dời từ {@code portal.dto.response} sang {@code portal.pdf} — thuần di
 * chuyển package để module này expose được qua {@code NamedInterface("pdf")}, không đổi field nào.
 */
@Builder
public record PortalBillingInfo(
        String beneficiaryName,
        String bankName,
        String accountNumber,
        String swiftCode,
        String address,
        /** {@code BillingProfile.currency}, mặc định {@code '$'}. Hoá đơn thật in "USD"/"$". */
        String currency
) {
}
