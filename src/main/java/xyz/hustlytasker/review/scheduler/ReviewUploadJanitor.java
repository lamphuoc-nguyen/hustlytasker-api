package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.UploadSession;
import xyz.hustlytasker.webhook.entity.WebhookEvent;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.UploadSessionRepository;
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;
import xyz.hustlytasker.review.service.ReviewPipelineService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Người dọn dẹp của F06 (F1/F2 + F3) và của F16 (sweep <b>(d)</b>).
 *
 * <p>F1 và F2 tồn tại vì cùng một lý do: giữa {@code initiate} và {@code complete}, server không biết
 * gì cả — trình duyệt đang PUT thẳng lên R2. Người dùng đóng tab, mất mạng, hay đổi ý thì không có
 * request nào báo cho ta. Không có janitor, những phiên đó nằm lại mãi ở {@code UPLOADING} và
 * multipart treo trên R2 <b>vẫn tính tiền lưu trữ</b>.
 *
 * <p>Mỗi phần tử được xử lý trong transaction riêng (F1/F2 qua {@link ReviewUploadJanitorWorker}), và bọc
 * try/catch riêng — đúng khuôn {@code WorkspaceHardDeleteScheduler} của F02: một phần tử hỏng không
 * được phép làm cả mẻ dọn đêm đó chết theo.
 *
 * <p>F3 sinh sau hai cái kia (2026-08-25) và có lý do khác hẳn: nó không dọn rác, nó <b>hứng sự kiện
 * bị mất</b>. Xem javadoc của {@code ReviewPipelineService#reconcileWithMux}.
 *
 * <p>Dùng {@link Clock} tiêm được (F05 A9) nên test cửa sổ hết hạn không cần {@code Thread.sleep}.
 *
 * <p><b>F16 D8 thêm sweep (d)</b> — re-enqueue webhook đã ghi sổ mà chưa xử lý. Đó là sweep thứ tư mà
 * class diagram của F16 vẽ cho {@code ReviewJanitorFn}, và là cái duy nhất trong bốn cái đó chưa từng có
 * code. Xem javadoc {@link #reenqueueUnprocessedWebhooks()}.
 *
 * <p><b>Ba nhịp cũ giữ NGUYÊN (F16 D11).</b> Diagram vẽ cả năm sweep gộp vào một lượt 20:00 UTC — đó là
 * hình dạng của Vercel ({@code vercel.json} một dòng cho một route), không phải yêu cầu sản phẩm, và D1 đã
 * bỏ mô hình hosting đó. Gộp theo diagram sẽ biến {@link #reconcileStuckProcessingVersions()} từ vòng 10
 * phút thành vòng 24 giờ — một hồi quy NGƯỜI DÙNG THẤY ĐƯỢC trên code đã ship, mà javadoc của chính
 * method đó đã viết sẵn lý do không được làm vậy. Sweep mới vì thế có nhịp riêng.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewUploadJanitor {

    /** OC E1 — tên khoá {@code ScheduledJobLock}, mỗi cron một khoá riêng (năm nhịp khác nhau, không chặn lẫn nhau). */
    public static final String LOCK_EXPIRE_INFLIGHT = "review.upload.expire-inflight";
    public static final String LOCK_STUCK_UPLOADED = "review.upload.stuck-uploaded";
    public static final String LOCK_STUCK_PROCESSING = "review.upload.stuck-processing";
    public static final String LOCK_REENQUEUE_WEBHOOKS = "review.upload.reenqueue-webhooks";
    public static final String LOCK_TRASH_EXPIRED_FAILED = "review.upload.trash-expired-failed";

    private final ReviewProperties properties;
    private final UploadSessionRepository uploadSessionRepository;
    private final ReviewVersionRepository versionRepository;
    private final ReviewUploadJanitorWorker worker;
    private final ReviewPipelineService pipelineService;
    /** F16 D8 — sweep (d). */
    private final WebhookEventRepository webhookEventRepository;
    /**
     * F16 D8 — "inngest.send" của diagram dịch sang đây. Phải đi qua worker có {@code @Transactional}:
     * phát sự kiện ngoài transaction thì {@code @ApplicationModuleListener} (= AFTER_COMMIT) BỬe QUA nó
     * trong im lặng. Xem javadoc {@link ReviewWebhookReenqueueWorker}.
     */
    private final ReviewWebhookReenqueueWorker reenqueueWorker;
    private final Clock clock;
    private final ScheduledJobLock jobLock;

    /** F1 / edge8: phiên quá hạn mà chưa complete cũng chưa abort. */
    @Scheduled(cron = "0 15 * * * *")
    public void expireInflightUploads() {
        jobLock.runExclusive(LOCK_EXPIRE_INFLIGHT, this::expireInflightUploadsLocked);
    }

    private void expireInflightUploadsLocked() {
        List<UploadSession> expired = uploadSessionRepository.findExpiredInflight(LocalDateTime.now(clock));
        if (expired.isEmpty()) {
            return;
        }
        log.info("F06 janitor: {} phiên upload quá hạn cần dọn", expired.size());
        for (UploadSession session : expired) {
            try {
                worker.expireOne(session);
            } catch (RuntimeException e) {
                log.error("F06 janitor: không dọn được phiên {}", session.getId(), e);
            }
        }
    }

    /**
     * F2 / edge7: version kẹt ở {@code UPLOADED}.
     *
     * <p>Đây là mẻ lưới hứng những gì lọt qua edge2: {@code completeUpload} đã claim sang UPLOADED
     * rồi chết trước khi kịp {@code driveCompletion} (process bị kill, DB rớt giữa chừng). Nếu edge2
     * bị ai đó gỡ đi, chính janitor này sẽ là nơi triệu chứng xuất hiện — mỗi ngày một ít.
     */
    @Scheduled(cron = "0 45 * * * *")
    public void reconcileStuckUploadedVersions() {
        jobLock.runExclusive(LOCK_STUCK_UPLOADED, this::reconcileStuckUploadedVersionsLocked);
    }

    private void reconcileStuckUploadedVersionsLocked() {
        LocalDateTime threshold = LocalDateTime.now(clock)
                .minusMinutes(properties.getUpload().getStuckUploadedMinutes());
        List<ReviewVersion> stuck = versionRepository
                .findByPipelineStatusAndUpdatedAtBefore(ReviewPipelineStatus.UPLOADED, threshold);
        for (ReviewVersion version : stuck) {
            try {
                worker.failStuckUploaded(version.getId(), version.getWorkspaceId());
            } catch (RuntimeException e) {
                log.error("F06 janitor: không đánh FAILED được version {}", version.getId(), e);
            }
        }
        if (!stuck.isEmpty()) {
            log.warn("F06 janitor: {} version kẹt ở UPLOADED đã bị đánh FAILED", stuck.size());
        }
    }

    /**
     * F3: version kẹt ở {@code PROCESSING} — webhook của Mux có thể đã lạc mất.
     *
     * <p><b>Không có worker riêng ở đây</b>, khác F1/F2: {@code reconcileWithMux} đã là
     * {@code @Transactional} trên một bean KHÁC, nên lời gọi này đi qua proxy đúng như mong muốn.
     * Vòng lặp vẫn bọc try/catch từng phần tử theo đúng khuôn hai cái trên.
     *
     * <p>Chạy 10 phút một lần chứ không phải mỗi giờ như F1/F2: đây là thứ duy nhất đứng giữa "video
     * xong rồi" và "người dùng nhìn thấy nó xong", nên độ trễ ở đây là độ trễ người dùng cảm nhận
     * được. Quét khi không có gì kẹt tốn đúng một câu SELECT.
     */
    @Scheduled(cron = "0 5/10 * * * *")
    public void reconcileStuckProcessingVersions() {
        jobLock.runExclusive(LOCK_STUCK_PROCESSING, this::reconcileStuckProcessingVersionsLocked);
    }

    private void reconcileStuckProcessingVersionsLocked() {
        LocalDateTime threshold = LocalDateTime.now(clock)
                .minusMinutes(properties.getUpload().getStuckProcessingMinutes());
        List<ReviewVersion> stuck = versionRepository
                .findByPipelineStatusAndUpdatedAtBefore(ReviewPipelineStatus.PROCESSING, threshold);
        if (stuck.isEmpty()) {
            return;
        }
        log.info("F06 janitor F3: {} version kẹt ở PROCESSING, đang đối chiếu với Mux", stuck.size());
        for (ReviewVersion version : stuck) {
            try {
                pipelineService.reconcileWithMux(version.getId());
            } catch (RuntimeException e) {
                // Mux lỗi/timeout: KHÔNG đánh FAILED, chỉ bỏ qua để lượt sau hỏi lại. Cùng lý lẽ với
                // E2 — đánh FAILED là chốt cửa vĩnh viễn, còn đây mới chỉ là "chưa hỏi được".
                log.error("F06 janitor F3: không đối chiếu được version {}", version.getId(), e);
            }
        }
    }

    /**
     * <b>F16 D8 — sweep (d): webhook đã ghi sổ mà chưa ai xử lý.</b>
     *
     * <h3>Lỗ thủng nó vá</h3>
     * {@code MuxWebhookController} ghi sổ rồi {@code publishEvent} và trả 200 ngay. Nếu
     * {@code ReviewPipelineListener} hỏng, dòng {@code WebhookEvent} nằm lại với {@code processedAt = NULL}
     * <b>vĩnh viễn</b>, và trước lượt này <b>không truy vấn nào trong dự án còn nhìn thấy nó</b>. Sweep (c)
     * ở trên chỉ hứng được trường hợp version kẹt ở {@code PROCESSING}; một webhook hỏng vì lý do khác
     * không có lưới nào ở dưới. Chính msg#49 của diagram cũng nói thẳng là nó dựa vào sweep này
     * ("send lỗi chỉ log — vẫn trả 200, janitor (d) sẽ re-enqueue").
     *
     * <h3>Vì sao an toàn khi gửi lại</h3>
     * Re-enqueue chỉ phát lại {@code MuxWebhookReceivedEvent} mang đúng một id; nội dung vẫn nằm yên trong
     * bảng. {@code applyWebhook} kết thúc bằng CAS {@code markProcessed} ({@code WHERE processedAt IS NULL}),
     * nên gửi trùng là no-op — sweep <b>idempotent theo cấu tạo</b>, và đó là toàn bộ lý do F16 D2 kết
     * luận không cần lock nào cả.
     *
     * <h3>Hai chỗ khác diagram, cả hai đều là vá lỗ hổng của thiết kế cũ</h3>
     * <ol>
     *   <li><b>Lọc {@code provider = "mux"}.</b> Diagram bỏ vế này vì Mux là provider duy nhất nó vẽ, nhưng
     *       cột {@code provider} có thật và {@code CalendarWebhookRoute} (D10 — không build, nhưng có thể
     *       build sau) sẽ ghi vào đúng bảng này. Thiếu vế lọc, một sự kiện calendar sẽ bị đẩy thẳng vào
     *       handler của Mux. Giá của vế này là một vị ngữ.</li>
     *   <li><b>Thư chết có tiếng.</b> Diagram đơn giản là thôi gửi lại sau 7 ngày, tức biến một sự kiện
     *       HỮNG thành một sự kiện VÔ HÌNH. Xoá thì tệ hơn (huỷ luôn bằng chứng duy nhất). Nên ở đây: log
     *       {@code WARN} kèm id và <b>để nguyên dòng</b>. Đây cũng là cơ chế sinh bằng chứng cho
     *       {@code OPEN_ITEMS.md} <b>H19</b> — ngày WARN này xuất hiện thật là ngày câu hỏi "có cần retry
     *       framework không" mới có dữ liệu để trả lời.</li>
     * </ol>
     *
     * <h3>Nhịp và giờ</h3>
     * Mỗi giờ, phút 25 — nhịp riêng theo D11, và phút 25 để không đụng ba nhịp sẵn có (:15, :45, và :05
     * mỗi 10 phút) trên pool <b>1 thread</b> mà D13/H20 ghi là đang được dựa vào. {@code zone = "UTC"} +
     * {@code clock.withZone(UTC)} là D3: ghim cả giờ nổ lẫn phép trừ thời gian, không phải mỗi cái đầu.
     */
    @Scheduled(cron = "0 25 * * * *", zone = "UTC")
    public void reenqueueUnprocessedWebhooks() {
        jobLock.runExclusive(LOCK_REENQUEUE_WEBHOOKS, this::reenqueueUnprocessedWebhooksLocked);
    }

    private void reenqueueUnprocessedWebhooksLocked() {
        ReviewProperties.Webhook config = properties.getWebhook();
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
        LocalDateTime notAfter = now.minusHours(config.getReenqueueMinAgeHours());
        LocalDateTime notBefore = now.minusDays(config.getReenqueueMaxAgeDays());

        List<WebhookEvent> stale = webhookEventRepository
                .findUnprocessedInWindow(WebhookEvent.PROVIDER_MUX, notAfter, notBefore);
        int republished = 0;
        for (WebhookEvent event : stale) {
            try {
                reenqueueWorker.republish(event.getId());
                republished++;
            } catch (RuntimeException e) {
                // Cùng khuôn ba sweep trên: một sự kiện không phát lại được không kéo cả lượt theo.
                log.error("F16 janitor (d): không phát lại được webhook {}", event.getId(), e);
            }
        }
        if (republished > 0) {
            log.info("F16 janitor (d): phát lại {} webhook Mux chưa xử lý (cửa sổ {}h..{}d)",
                    republished, config.getReenqueueMinAgeHours(), config.getReenqueueMaxAgeDays());
        }

        List<WebhookEvent> deadLettered = webhookEventRepository.findPermanentlyUnprocessed(
                WebhookEvent.PROVIDER_MUX, notBefore, PageRequest.of(0, config.getDeadLetterLogLimit()));
        for (WebhookEvent event : deadLettered) {
            // KHÔNG xoá. Dòng này là bằng chứng duy nhất một webhook đã mất hẳn — xem H17 (bảng này cố ý
            // chưa có sweep retention nào) và H19.
            log.warn("F16 janitor (d): webhook {} (nhận {}) quá {} ngày vẫn chưa xử lý — THƯ CHẾT, "
                            + "không phát lại nữa, dòng được giữ nguyên làm bằng chứng",
                    event.getId(), event.getReceivedAt(), config.getReenqueueMaxAgeDays());
        }
    }
    /**
     * <b>OC C1 (N51 · Q-OC-9 = 7 ngày)</b> — version FAILED quá {@code failed-retention-days} ⇒ thùng rác + xoá object R2.
     *
     * <p>Hạn mức đã được trả NGAY lúc FAILED ({@code sumLiveBytesByWorkspaceIds} loại FAILED); sweep này chỉ dọn rác R2 (nhánh
     * magic-bytes sai và Mux errored để object lại) và để danh sách của khách không đầy bản hỏng. Giữ 7 ngày để khách kịp thấy
     * bản hỏng mà up lại. Purge thùng rác F16 còn dry-run (H16) nên object phải xoá ở đây, không chờ purge.
     *
     * <p>Gắn vào janitor sẵn có, không phải cron đánh số mới. Ngày một lần, 03:35 UTC — phút 35 không đụng :05/:15/:25/:45 trên
     * pool 1 thread (D13/H20). Cùng khuôn per-item: một version hỏng không kéo cả lượt.
     */
    @Scheduled(cron = "0 35 3 * * *", zone = "UTC")
    public void trashExpiredFailedVersions() {
        jobLock.runExclusive(LOCK_TRASH_EXPIRED_FAILED, this::trashExpiredFailedVersionsLocked);
    }

    private void trashExpiredFailedVersionsLocked() {
        ReviewProperties.Upload config = properties.getUpload();
        LocalDateTime cutoff = LocalDateTime.now(clock).minusDays(config.getFailedRetentionDays());
        List<ReviewVersion> expired = versionRepository.findExpiredFailed(cutoff, Limit.of(config.getFailedSweepBatchSize()));
        int trashed = 0;
        for (ReviewVersion version : expired) {
            try {
                if (worker.trashExpiredFailed(version.getId(), version.getAssetId(), cutoff)) {
                    trashed++;
                }
            } catch (RuntimeException e) {
                log.error("OC C1 janitor: không dọn được version FAILED {}", version.getId(), e);
            }
        }
        if (trashed > 0) {
            log.info("OC C1 janitor: {} version FAILED quá {} ngày đã vào thùng rác, object R2 đã xoá",
                    trashed, config.getFailedRetentionDays());
        }
    }
}
