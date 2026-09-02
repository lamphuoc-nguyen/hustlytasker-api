package xyz.hustlytasker.notification.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.notification.repository.NotificationRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * F16 D4 — {@code CronCleanupNotifications} của class diagram ("archived hơn 30 ngày", "read hơn 90 ngày").
 *
 * <h2>Vì sao nó cần tồn tại</h2>
 * Trước lượt này, method duy nhất trên bảng {@code Notification} có hình dạng {@code deleteMany} là
 * {@code deleteAllArchived(userId)} — <b>theo từng người và do chính người đó bấm nút</b>. Không có gì
 * trên đời xoá theo tuổi, nên bảng này <b>tích luỹ vĩnh viễn</b>: mỗi lần giao task, mời workspace,
 * bình luận, quyết định của khách đều đẻ một dòng, và không dòng nào tự đi.
 *
 * <h2>Vì sao là {@code @Scheduled}, không phải {@code GET /api/cron/cleanup-notifications}</h2>
 * Quyết định D1 của F16 (2026-09-02), giữ nguyên đường mà F12-D1 đã chọn và {@code OPEN_ITEMS.md} H13
 * đã đóng: cái vỏ HTTP + {@code CRON_SECRET} mà diagram vẽ là hình dạng của Vercel Cron, thứ không tồn
 * tại trên VPS + Caddy này. Dựng một endpoint công khai không ai gọi là thêm bề mặt tấn công để mô
 * phỏng một kiến trúc không có ở đây.
 *
 * <h2>Hai cửa sổ, và điều schema KHÔNG cho diễn đạt</h2>
 * Diagram vẽ "read hơn 90 ngày", nhưng {@code Notification} <b>không có cột {@code readAt}</b> (14 cột,
 * đã kiểm) — cũng không có {@code archivedAt}. Cả hai sweep vì thế khoá theo {@code createdAt}. Hệ quả
 * thật, nói ra thay vì giấu: một thông báo tạo 100 ngày trước rồi mới được đọc hôm qua vẫn bị dọn ngay
 * lượt tới. Đó là xấp xỉ mà schema ép, không phải lựa chọn — và nó chỉ đi một chiều an toàn
 * ({@code isRead} không bao giờ quay về false), nên không bao giờ dọn nhầm một thông báo CHƯA đọc.
 *
 * <h2>H10 không bị đụng tới</h2>
 * {@code OPEN_ITEMS.md} H10 ghi một cửa sổ gửi email trùng đã biết của digest — một đánh đổi user đã
 * chốt (2026-08-30). Cửa sổ đó rộng vài <b>phút</b>; hai cửa sổ ở đây là 30 và 90 <b>ngày</b>. Một dòng
 * đủ già để bị dọn thì đã nằm ngoài mọi tranh chấp digest có thể có, nên KHÔNG có vế
 * {@code emailSentAt} nào ở đây — thêm nó là bịa ra sự bảo vệ cho một tình huống không xảy ra được.
 *
 * <h2>Đồng hồ pin UTC ở CẢ HAI nửa (D3)</h2>
 * {@code zone = "UTC"} ghim giờ nổ, còn {@code clock.withZone(ZoneOffset.UTC)} ghim phép trừ ngày.
 * Ghim mỗi cái đầu là nửa vời: {@code minusDays(30)} sẽ vẫn chạy trên múi giờ mặc định của JVM. Prod
 * đang là {@code TZ: UTC} nên hôm nay hai đường cho cùng kết quả — ghim để nó vẫn đúng vào ngày ai đó
 * đổi biến môi trường ấy.
 *
 * <h2>Không có {@code @Transactional} ở mức lượt quét, và không cần worker riêng</h2>
 * Mỗi sweep là MỘT câu {@code DELETE} gộp; transaction thật nằm ngay trên câu {@code @Modifying} của
 * repository — đúng bài học F04-1 mà {@code GuestShareJanitor} đã ghi (query {@code @Modifying} gọi từ
 * {@code @Scheduled} mà không có transaction thì ném {@code TransactionRequiredException}, bị nuốt, và
 * cron chạy "xanh" mà không dọn được dòng nào). Không có việc gì làm từng dòng ở đây, nên không có
 * worker per-item như {@code ReviewUploadJanitorWorker}.
 *
 * <p>Hai sweep bọc try/catch RIÊNG: một câu hỏng không được kéo câu kia theo — cùng nguyên tắc cô lập
 * lỗi mà {@code WorkspaceHardDeleteScheduler} áp cho từng workspace.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationCleanupScheduler {

    private final NotificationRepository notificationRepository;
    /** F05 A9 — đồng hồ tiêm được, để test cửa sổ 30/90 ngày không phải chờ 30/90 ngày. */
    private final Clock clock;

    @Value("${app.notification.cleanup-archived-retention-days:30}")
    private int archivedRetentionDays;

    @Value("${app.notification.cleanup-read-retention-days:90}")
    private int readRetentionDays;

    /**
     * 03:20 UTC hằng ngày.
     *
     * <p>Giờ chọn có chủ đích, không tuỳ tiện: pool của scheduler là <b>1 thread</b> và điều đó đang
     * được dựa vào (D13 / {@code OPEN_ITEMS.md} H20), nên các cron nặng phải xếp hàng chứ không chồng
     * lên nhau. Khung 03h đang có {@code WorkspaceHardDeleteScheduler} (03:00) và
     * {@code GuestShareJanitor} (03:40); 03:20 nằm gọn vào khoảng trống giữa hai cái đó.
     *
     * <p>Hằng ngày chứ không hằng giờ: cửa sổ ngắn nhất là 30 <b>ngày</b>, nên quét mỗi giờ chỉ đổi
     * thời điểm một dòng biến mất trong phạm vi vài giờ trên một tuổi thọ 30 ngày — không ai thấy được.
     */
    @Scheduled(cron = "0 20 3 * * *", zone = "UTC")
    public void cleanupExpiredNotifications() {
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneOffset.UTC));

        int archived = 0;
        try {
            archived = notificationRepository.deleteArchivedOlderThan(now.minusDays(archivedRetentionDays));
        } catch (RuntimeException e) {
            log.error("F16 cleanup-notifications: sweep 'archived' hỏng", e);
        }

        int read = 0;
        try {
            read = notificationRepository.deleteReadOlderThan(now.minusDays(readRetentionDays));
        } catch (RuntimeException e) {
            log.error("F16 cleanup-notifications: sweep 'read' hỏng", e);
        }

        // Không có HTTP response nào ở đây (D1 bỏ cái vỏ route), nên DÒNG LOG NÀY là bằng chứng duy
        // nhất một lượt quét đã chạy. Log cả khi bằng 0: "chạy và không có gì để dọn" và "không chạy"
        // là hai chuyện khác nhau, và chỉ dòng này phân biệt được chúng.
        log.info("F16 cleanup-notifications: đã xoá {} thông báo đã lưu trữ (>{} ngày), "
                        + "{} thông báo đã đọc (>{} ngày)",
                archived, archivedRetentionDays, read, readRetentionDays);
    }
}
