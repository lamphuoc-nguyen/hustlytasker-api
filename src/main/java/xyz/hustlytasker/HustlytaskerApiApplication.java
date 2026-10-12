package xyz.hustlytasker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * {@code @EnableScheduling} nằm ở {@code common.config.SchedulingConfig} (N68: bật/tắt bằng {@code app.scheduling.enabled},
 * mặc định bật). Lịch cron và pool dưới đây vẫn đúng như cũ.
 *
 * <h2>Pool scheduler = 2 (OC E2, 2026-09-23) — đọc trước khi đổi</h2>
 * {@code spring.task.scheduling.pool.size} ({@code application.yml}, env {@code SCHEDULER_POOL_SIZE}, mặc định 2), thread
 * {@code hustly-cron-*}. Trước E2 không có khoá đó ⇒ pool mặc định 1 thread, mọi cron xếp hàng tuần tự (F16 D13).
 *
 * <h3>Điều KHÔNG đổi theo pool — sửa lại F16 D13</h3>
 * Comment D13 cũ viết "tăng pool ⇒ hai lượt của cùng một sweep có thể gặp nhau, âm thầm vô hiệu hoá F16 D2". <b>Sai.</b> Spring
 * chỉ lên lịch lượt kế của một cron SAU KHI lượt đang chạy xong ({@code ReschedulingRunnable}), nên trong MỘT instance một cron
 * không bao giờ tự chồng lên chính nó, pool bao nhiêu cũng vậy — đo trên Spring 7.0.9 lúc chốt Q-OC-17, ghim ở
 * {@code SchedulerPoolIntegrationTest.aCronJobNeverOverlapsItselfEvenWithAFreeThread}. Hai lượt của cùng job chỉ gặp nhau khi có
 * từ hai instance — việc của {@code common.scheduling.ScheduledJobLock} (OC E1, OPEN_ITEMS H2).
 *
 * <h3>Điều ĐỔI theo pool: các job KHÁC NHAU cùng phút chạy song song</h3>
 * Soát 2026-09-23 (prod {@code TZ=UTC} nên mọi cron cùng một múi):
 * <ul>
 *   <li><b>:00</b> {@code TaskDeadlineScheduler} ∥ {@code ClientFeedbackReopenJob} (∥ hard-delete 03:00, {@code CommentAttachmentJanitor}
 *       04:00, purge 20:00): hai cron task đều đổi {@code Task.status} qua CAS có {@code version}. Hard-delete ∥ cron task: CAS trên
 *       task vừa bị xoá cập nhật 0 hàng; {@code Notification.taskId} không có FK nên không chặn lệnh xoá task.</li>
 *   <li><b>:05</b> digest ∥ {@code reconcileStuckProcessingVersions} — khác bảng.</li>
 *   <li><b>:15</b> {@code expireInflightUploads} (UPLOADING) ∥ reconcile (PROCESSING) · <b>:45</b> {@code reconcileStuckUploadedVersions}
 *       (UPLOADED) ∥ reconcile — tập hàng rời nhau theo {@code pipelineStatus}.</li>
 *   <li><b>:25</b> {@code reenqueueUnprocessedWebhooks} ∥ reconcile: cả hai có thể áp trạng thái Mux lên cùng một version — nhưng
 *       đường webhook HTTP vốn đã chạy song song với reconcile từ F06, nên đây không phải lớp race mới.</li>
 *   <li><b>:35</b> {@code BillingJanitor} ∥ reconcile (∥ {@code trashExpiredFailedVersions} 03:35, FAILED) — khác bảng / khác status.</li>
 *   <li><b>03:40</b> {@code AuditLogRetentionJanitor} ∥ {@code GuestShareJanitor} — khác bảng.</li>
 * </ul>
 * Thêm cron mới thì thêm dòng vào đây nếu nó cùng phút với cron sẵn có.
 *
 * <h3>Vì sao 2, không hơn — ngân sách connection</h3>
 * Mỗi job có {@code ScheduledJobLock} giữ một connection rảnh suốt lượt + connection làm việc của chính nó. Pool Hikari mặc định
 * 10; 03:35 UTC = 10:35 giờ Việt Nam, giờ làm việc. Pool 2 ⇒ tệ nhất 4 connection cho cron, HTTP còn ≥ 6. Hai thread đủ cho mục
 * đích của E2: một job chậm (digest gửi thư, đối soát Paddle, quét R2, purge khi H16 bật xoá thật) không còn làm trễ
 * {@code ReviewUploadJanitor.reconcileStuckProcessingVersions} (nhịp 10 phút, độ trễ người dùng thấy). Tăng lên 3+ thì tính lại
 * ngân sách này (hoặc nâng {@code spring.datasource.hikari.maximum-pool-size}).
 *
 * <p>Bật virtual thread ({@code spring.threads.virtual.enabled}) thì Spring Boot đổi scheduler sang
 * {@code SimpleAsyncTaskScheduler} và bỏ qua {@code pool.size} — {@code SchedulerPoolIntegrationTest} sẽ đỏ; quyết lại cả đoạn này.
 */
@SpringBootApplication
public class HustlytaskerApiApplication {

	public static void main(String[] args) {
		SpringApplication.run(HustlytaskerApiApplication.class, args);
	}

}
