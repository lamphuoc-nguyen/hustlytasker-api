package xyz.hustlytasker.notification;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * F12 Giai đoạn D — BẢNG DÙNG CHUNG cho hai bản {@code isInQuietHours}.
 *
 * <p><b>Vì sao một bảng dùng chung thay vì hai bộ case viết riêng.</b> Giai đoạn C cố ý KHÔNG tách
 * {@code isInQuietHours} thành helper chung: cả hai bản đều 5 dòng đọc thẳng, và một helper tĩnh nhận
 * thêm tham số {@code zone} sẽ dài hơn chính nó (xem javadoc {@code NotificationDigestScheduler}). Cái
 * giá của quyết định đó là RỦI RO TRÔI LỆCH — và rủi ro đó rất cụ thể, không trừu tượng: nếu cổng email
 * tính "đang im lặng" khác cron digest, thì một lá thư bị hoãn ở đường này rồi bắn ra ở đường kia, tức
 * giờ im lặng của người dùng thủng mà không có lỗi nào.
 *
 * <p>Bảng này là thứ trả cái giá đó. Hai test ở hai package
 * ({@code notification.service.impl} và {@code notification.scheduler}) chạy ĐÚNG bảng này qua ĐÚNG hai
 * bản cài. Sửa một bản mà quên bản kia thì một trong hai đỏ ngay.
 *
 * <p><b>Quy ước cận được ghim ở đây, không chỉ trong javadoc:</b> bao gồm giờ {@code start}, KHÔNG bao
 * gồm giờ {@code end}. 22→7 nghĩa là im lặng từ 22:00:00 tới 06:59:59.
 */
public final class QuietHoursCases {

    private QuietHoursCases() {
    }

    /** Cùng giá trị với default của {@code app.notification.quiet-hours-zone}. */
    public static final String ZONE = "Asia/Ho_Chi_Minh";

    public record Case(Integer start, Integer end, int hourOfDay, boolean expected, String why) {
    }

    /**
     * Đồng hồ cố định sao cho giờ ĐỊA PHƯƠNG theo {@link #ZONE} đúng bằng {@code hourOfDay}.
     *
     * <p>Phút 30 chứ không phải 00: một lỗi lệch-một ở biên giờ (dùng {@code >} thay {@code >=}) vẫn
     * hiện ra qua các case biên của bảng, còn đứng đúng 00:00 thì dễ che mất lỗi làm tròn.
     */
    public static Clock clockAtLocalHour(int hourOfDay) {
        ZoneId zone = ZoneId.of(ZONE);
        return Clock.fixed(
                LocalDateTime.of(2026, 8, 30, hourOfDay, 30).atZone(zone).toInstant(),
                zone);
    }

    public static List<Case> all() {
        return List.of(
                // --- không có giờ im lặng ---
                new Case(null, null, 3, false, "cả hai null = không đặt giờ im lặng"),
                new Case(22, null, 23, false, "thiếu một vế thì không có khoảng nào"),
                new Case(null, 7, 3, false, "thiếu một vế thì không có khoảng nào"),
                new Case(22, 22, 22, false,
                        "start == end là khoảng RỖNG, không phải im lặng 24/24 — muốn im hẳn thì đã có "
                                + "emailEnabled=false hoặc mode OFF"),

                // --- khoảng thường, không vắt qua nửa đêm: 9 → 17 ---
                new Case(9, 17, 8, false, "trước khoảng"),
                new Case(9, 17, 9, true, "ĐÚNG giờ start — cận dưới BAO GỒM"),
                new Case(9, 17, 12, true, "giữa khoảng"),
                new Case(9, 17, 16, true, "giờ cuối còn nằm trong"),
                new Case(9, 17, 17, false, "ĐÚNG giờ end — cận trên KHÔNG bao gồm"),
                new Case(9, 17, 20, false, "sau khoảng"),

                // --- khoảng VẮT QUA NỬA ĐÊM: 22 → 7. Đây là case mà một phép so ngây thơ
                //     (h >= start && h < end) sai TOÀN BỘ, và cũng là khoảng người dùng hay đặt nhất.
                new Case(22, 7, 21, false, "ngay trước khi bắt đầu im lặng"),
                new Case(22, 7, 22, true, "ĐÚNG giờ start"),
                new Case(22, 7, 23, true, "trước nửa đêm"),
                new Case(22, 7, 0, true, "SAU nửa đêm — vế mà phép so ngây thơ bỏ sót"),
                new Case(22, 7, 3, true, "giữa đêm"),
                new Case(22, 7, 6, true, "giờ cuối còn nằm trong"),
                new Case(22, 7, 7, false, "ĐÚNG giờ end — cận trên KHÔNG bao gồm"),
                new Case(22, 7, 12, false, "giữa trưa, ngoài khoảng"));
    }
}
