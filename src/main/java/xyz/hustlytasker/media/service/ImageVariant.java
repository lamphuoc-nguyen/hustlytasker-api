package xyz.hustlytasker.media.service;

/**
 * P8 Giai đoạn F — bốn biến thể ảnh, mỗi cái một bộ tham số RIÊNG.
 *
 * <h2>⚠️ Checklist mô tả bốn endpoint bằng MỘT bộ tham số, và điều đó sai</h2>
 * Mục F1a/F3 viết như thể cả bốn đều "10 MB, 512×512". Đối chiếu hệ cũ
 * ({@code upload-actions.ts}) cho thấy <b>không hai cái nào giống nhau</b>:
 *
 * <table border="1">
 *   <caption>Tham số thật của hệ cũ</caption>
 *   <tr><th>Biến thể</th><th>Trần dung lượng</th><th>Kích thước</th><th>Cách khớp khung</th><th>Chất lượng</th><th>Dòng</th></tr>
 *   <tr><td>{@code AVATAR}</td><td>10 MB</td><td>512×512</td><td>cover, giữa</td><td>85</td><td>{@code :134,144-148}</td></tr>
 *   <tr><td>{@code PAYMENT_QR}</td><td><b>4 MB</b></td><td><b>800×800</b></td><td><b>inside, không phóng to</b></td><td><b>90 lossless</b></td><td>{@code :69,79-87}</td></tr>
 *   <tr><td>{@code PROFILE_BANNER}</td><td>10 MB</td><td><b>1500×500</b></td><td>cover, giữa</td><td>85</td><td>{@code :221,228-229}</td></tr>
 *   <tr><td>{@code PROFILE_LOGO}</td><td><b>5 MB</b></td><td>512×512</td><td>cover, giữa</td><td>90</td><td>{@code :268,275-276}</td></tr>
 * </table>
 *
 * <p>Ba khác biệt <b>quan sát được</b>, không phải chi tiết nội bộ: banner là ảnh CHỮ NHẬT
 * 1500×500 (ép nó thành 512×512 sẽ méo mọi banner đang có), và QR dùng {@code inside} +
 * {@code lossless} vì <b>một mã QR bị crop hoặc bị nén mất nét là một mã QR không quét được</b> —
 * đó là lý do hệ cũ chọn khác cho riêng nó. Xem finding {@code P8-18}.
 */
public enum ImageVariant {

    AVATAR("avatar", 10L * 1024 * 1024, 512, 512, Fit.COVER, 85, false),
    PAYMENT_QR("payment-qr", 4L * 1024 * 1024, 800, 800, Fit.INSIDE, 90, true),
    PROFILE_BANNER("profile-banner", 10L * 1024 * 1024, 1500, 500, Fit.COVER, 85, false),
    PROFILE_LOGO("profile-logo", 5L * 1024 * 1024, 512, 512, Fit.COVER, 90, false),
    /** VX-E01 — a brand's image: the same square as the agency logo. */
    CLIENT_LOGO("client-logo", 5L * 1024 * 1024, 512, 512, Fit.COVER, 90, false);

    /** Cách khớp ảnh vào khung — hai chế độ của {@code sharp} mà hệ cũ dùng. */
    public enum Fit {
        /** Lấp đầy khung rồi cắt phần thừa, canh giữa. {@code sharp: fit cover, position center}. */
        COVER,
        /** Thu vào trong khung, giữ tỉ lệ, KHÔNG phóng to ảnh nhỏ. {@code sharp: fit inside, withoutEnlargement}. */
        INSIDE
    }

    private final String filenamePrefix;
    private final long maxBytes;
    private final int width;
    private final int height;
    private final Fit fit;
    private final int quality;
    private final boolean lossless;

    ImageVariant(String filenamePrefix, long maxBytes, int width, int height,
                 Fit fit, int quality, boolean lossless) {
        this.filenamePrefix = filenamePrefix;
        this.maxBytes = maxBytes;
        this.width = width;
        this.height = height;
        this.fit = fit;
        this.quality = quality;
        this.lossless = lossless;
    }

    public String filenamePrefix() { return filenamePrefix; }
    public long maxBytes() { return maxBytes; }
    public int width() { return width; }
    public int height() { return height; }
    public Fit fit() { return fit; }
    public int quality() { return quality; }
    public boolean lossless() { return lossless; }
}
