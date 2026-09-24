package xyz.hustlytasker.billing.service;

import xyz.hustlytasker.auth.service.MailBrand;

/**
 * OC F1 (BG6, Q-OC-20 = a) — agency đứng tên trên mọi thứ khách/guest nhìn thấy: thư, link {@code /r/}, cổng khách.
 *
 * <p>{@code agencyName}/{@code logoUrl}/{@code accent}/{@code showAgencyBranding} là đúng các giá trị cổng khách đã trả
 * ({@code PortalAppearanceView}, đọc từ {@code Profile} + {@code PortalAppearance.read}); {@code whiteLabel} là phần
 * MỚI — gói có cho giấu dấu HustlyTasker không (D-OC-2, xem {@link AgencyBrandService}).
 *
 * @param showAgencyBranding lựa chọn của agency ở cài đặt cổng: hiện logo + tên của mình hay dấu trung tính
 * @param whiteLabel         {@code true} ⇒ không nơi nào khách thấy được mang dấu HustlyTasker
 */
public record AgencyBrand(
        String agencyName,
        String logoUrl,
        String accent,
        boolean showAgencyBranding,
        boolean whiteLabel
) {

    /** Không tra được agency (workspace không thuộc profile nào, hoặc profile đã mất): thương hiệu sản phẩm. */
    public static AgencyBrand unknown() {
        return new AgencyBrand(null, null, null, true, false);
    }

    public MailBrand toMailBrand() {
        return new MailBrand(agencyName, whiteLabel);
    }
}
