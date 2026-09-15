package xyz.hustlytasker.review.media;

/**
 * BG3 (2026-09-15, Q-BG-1 = (a)) — hai nút chi phí của Mux khi tạo asset, gom vào MỘT record để ánh xạ gói → Mux chỉ
 * sống ở một chỗ ({@link #forPlanQuality}) và chuỗi {@code "2160p"} không rải ra ngoài package này.
 *
 * <p>Hợp đồng Mux (docs đọc 2026-09-15): {@code video_quality ∈ {basic, plus, premium}} — {@code basic} KHÔNG tính tiền
 * encode; {@code max_resolution_tier ∈ {1080p, 1440p, 2160p}} — mặc định {@code 1080p} khi bỏ trống, 4K là <b>opt-in</b>
 * ("we do not automatically ingest content at 4K so that you can avoid unexpectedly high ingest bills"). Hai trường độc
 * lập: docs cho ví dụ {@code basic} + {@code 2160p}.
 *
 * <p><b>Q-BG-1 = (a):</b> mọi gói encode {@code basic} (miễn phí, giữ nguyên hoá đơn hôm nay); chỉ {@code UHD_4K}
 * (Scale) mở tier {@code 2160p}. {@code BASIC} và {@code HD_1080P} cùng {@code 1080p} — hai giá trị đó chỉ khác nhau nếu
 * sau này chủ dự án chọn (b)/(c) trong checklist BG §2.1.
 *
 * @param videoQuality      giá trị gửi ở {@code video_quality}
 * @param maxResolutionTier giá trị gửi ở {@code max_resolution_tier}
 */
public record MuxEncodeProfile(String videoQuality, String maxResolutionTier) {

    /** Hành vi Java trước BG3 (basic, không tier ⇒ 1080p): dùng khi không suy được gói (BG-2). */
    public static final MuxEncodeProfile DEFAULT = new MuxEncodeProfile("basic", "1080p");

    /** Scale — "4K tới độ phân giải gốc" trên bảng giá. */
    public static final MuxEncodeProfile UHD_4K = new MuxEncodeProfile("basic", "2160p");

    /** Giá trị {@code Plan.videoQuality} mở 4K (CHECK V17:49: BASIC / HD_1080P / UHD_4K). */
    static final String PLAN_QUALITY_UHD_4K = "UHD_4K";

    /**
     * Ánh xạ {@code Plan.videoQuality} → profile. {@code null} hoặc giá trị lạ ⇒ {@link #DEFAULT} — một gói seed sai không
     * được phép mở 4K cho ai cả (đây là cần gạt chi phí).
     */
    public static MuxEncodeProfile forPlanQuality(String planVideoQuality) {
        return PLAN_QUALITY_UHD_4K.equals(planVideoQuality) ? UHD_4K : DEFAULT;
    }
}
