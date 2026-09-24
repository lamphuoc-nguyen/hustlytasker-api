package xyz.hustlytasker.auth.service;

/**
 * OC F1 (BG6, Q-OC-20 = a) — thương hiệu của MỘT lá thư gửi tới khách/guest: agency nào đứng tên, và có được giấu dấu
 * HustlyTasker không. Là một GIÁ TRỊ do nơi gọi tính sẵn (qua {@code billing.service.AgencyBrandService}), vì
 * {@code auth} là module nền — chỉ được phụ thuộc {@code user}/{@code common} — nên {@link EmailService} không tự tra
 * {@code Profile} hay gói cước được.
 *
 * <p>Chỉ 5 thư tới người NGOÀI agency nhận tham số này. Thư hệ thống/nhân viên (OTP, xác minh, mời workspace, task,
 * digest, billing) giữ thương hiệu HustlyTasker — đó là phạm vi đã chốt, không phải thiếu sót.
 *
 * @param agencyName tên agency ({@code Profile.name}); {@code null}/rỗng = không biết, thư dùng câu chữ trung tính
 * @param whiteLabel {@code true} ⇒ người gửi và tiêu đề mang tên agency thay cho HustlyTasker (D-OC-2, D-OC-3)
 */
public record MailBrand(String agencyName, boolean whiteLabel) {

    /** Thư mang thương hiệu sản phẩm, không gắn agency nào. */
    public static MailBrand product() {
        return new MailBrand(null, false);
    }

    public boolean hasAgencyName() {
        return agencyName != null && !agencyName.isBlank();
    }
}
