package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.review.service.ReviewTrashPurgeService;

/**
 * F16 D9 — sweep <b>(e)</b> của {@code ReviewJanitorFn}: {@code purgeExpiredTrash}.
 *
 * <h2>⚠️ Đọc trước khi đổi bất cứ thứ gì trong file này</h2>
 * {@link ReviewTrashPurgeService.PurgeMode#DRY_RUN} dưới đây là <b>hằng viết cứng, có chủ đích</b>. Nó
 * không đọc cấu hình, và {@code app.review.purge} <b>cố ý không có khoá nào</b> bật xoá thật. Đổi hằng
 * này thành {@code EXECUTE} là hành động phá huỷ nhất mà một dòng code trong dự án này có thể làm:
 * xoá vĩnh viễn trên <b>ba hệ thống</b> (DB + Mux + R2), với cascade sang {@code ReviewComment} —
 * <b>lịch sử bình luận của khách hàng</b>, bảng class diagram không vẽ. ({@code ShareLinkItem}/
 * {@code GuestSubscription} treo vào asset chứ không vào version nên không bị cuốn theo — sửa ở RV H1.)
 *
 * <p>Việc bật đó có mục riêng, trigger riêng: {@code OPEN_ITEMS.md} <b>H16</b>. Điều kiện ghi ở đó là
 * "sau khi log dry-run đã cho số thật qua vài lượt", không phải "khi thấy tiện". Và
 * <b>{@code OPEN_ITEMS.md} H20 gắn thêm một điều kiện</b>: từ lúc bật, sweep này bắt đầu gọi mạng tới
 * Mux/R2 trong khi pool scheduler chỉ có <b>1 thread</b> — nên phải quyết cùng lúc xem nó có cần
 * executor riêng không, kẻo một lượt purge chậm chặn mất {@code reconcileStuckProcessingVersions}
 * (nhịp 10 phút, độ trễ người dùng cảm nhận được).
 *
 * <h2>Vì sao là class riêng chứ không phải một method nữa trong {@link ReviewUploadJanitor}</h2>
 * Bốn sweep kia đều đọc-rồi-sửa-trạng-thái và hoàn tác được. Cái này xoá vĩnh viễn ba hệ thống. Tách
 * file để cảnh báo ở trên có chỗ đứng mà người sửa code buộc phải đi qua — chôn nó thành javadoc thứ
 * năm trong một file 5 method là cách chắc chắn nhất để không ai đọc.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewTrashPurgeJanitor {

    /** OC E1 — tên khoá {@code ScheduledJobLock}: một lượt purge trên toàn cụm. */
    public static final String LOCK_PURGE = "review.trash-purge";

    private final ReviewTrashPurgeService purgeService;
    private final ScheduledJobLock jobLock;

    /**
     * 20:00 UTC hằng ngày — đúng nhịp class diagram vẽ cho lượt {@code CronReviewJanitor}
     * ("review-janitor 20h UTC", KHỐI 4). D11 giữ ba nhịp cũ của {@link ReviewUploadJanitor} nguyên
     * vẹn và cho sweep mới nhịp riêng; đây là sweep duy nhất mà nhịp của diagram thật sự hợp — nó
     * quét một cửa sổ 30 ngày, nên quét ngày một lần là dư.
     *
     * <p>20:00 cũng nằm xa khung 03h nơi bốn cron dọn dẹp khác xếp hàng trên cùng một thread (D13/H20).
     */
    @Scheduled(cron = "0 0 20 * * *", zone = "UTC")
    public void purgeExpiredTrash() {
        // KHÔNG đổi hằng này. Xem javadoc class và OPEN_ITEMS H16.
        jobLock.runExclusive(LOCK_PURGE, () -> purgeService.purgeExpiredTrash(ReviewTrashPurgeService.PurgeMode.DRY_RUN));
    }
}
