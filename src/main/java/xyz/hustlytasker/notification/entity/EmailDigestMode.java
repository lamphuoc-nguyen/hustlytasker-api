package xyz.hustlytasker.notification.entity;

import java.util.Set;

/**
 * F12 — bốn giá trị hợp lệ của {@code NotificationPreference.emailDigestMode} (msg#43).
 *
 * <p><b>Vì sao là hằng số String chứ không phải {@code enum} Java:</b> cột trong baseline là {@code text} tự
 * do với default {@code 'REALTIME'}, KHÔNG phải native enum Postgres như {@code NotificationType}. Map một cột
 * text tự do thành {@code enum} Java làm mọi giá trị lạ (một dòng do hệ Next.js cũ ghi, một đợt import dữ
 * liệu sau này) NỔ ngay lúc ĐỌC — đúng bài học {@code TaskStatusCatalog} đã ghi lại cho {@code Task.status},
 * cột text tự do duy nhất còn lại của dự án. Đọc phải luôn khoan dung, GHI mới cần chặt: mọi lần ghi đi qua
 * {@link #isValid(String)}.
 *
 * <p>Pin bằng chính bảng {@link #VALID} — thêm một giá trị mới thì phải sửa ở đây, không rải string literal
 * trong service (cùng vai trò {@code TaskStatusCatalog} với {@code Task.status}).
 */
public final class EmailDigestMode {

    private EmailDigestMode() {
    }

    /** Gửi ngay khi có thông báo (default của cột trong baseline). */
    public static final String REALTIME = "REALTIME";

    /** Gom vào một email mỗi giờ — cron digest quét mode này mỗi lượt chạy. */
    public static final String HOURLY = "HOURLY";

    /** Gom vào một email mỗi ngày — cron digest chỉ quét mode này khi giờ UTC = 1 (msg#61). */
    public static final String DAILY = "DAILY";

    /**
     * Không gửi email nào. Khác {@code emailEnabled = false} ở chỗ nào? Về hành vi thì không khác — đây là
     * hai cột riêng biệt của baseline schema, và cổng email phải chặn khi BẤT KỲ vế nào bật (msg#11 vẽ đúng
     * một nhánh "email disabled/digest-off → skip"). Giữ cả hai vì schema có cả hai, không phải vì chúng
     * diễn đạt hai ý khác nhau.
     */
    public static final String OFF = "OFF";

    public static final Set<String> VALID = Set.of(REALTIME, HOURLY, DAILY, OFF);

    /** Regex dùng cho {@code @Pattern} ở tầng DTO — giữ chung nguồn với {@link #VALID} ngay bên trên. */
    public static final String PATTERN = "REALTIME|HOURLY|DAILY|OFF";

    public static boolean isValid(String mode) {
        return mode != null && VALID.contains(mode);
    }
}
