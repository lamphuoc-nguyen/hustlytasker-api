package xyz.hustlytasker.billing.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.SubscriptionEvent;
import xyz.hustlytasker.billing.entity.SubscriptionEventSource;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.gateway.GatewaySubscriptionSnapshot;
import xyz.hustlytasker.billing.gateway.PaymentGateway;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.repository.SubscriptionEventRepository;
import xyz.hustlytasker.billing.service.BillingNotifier;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.webhook.entity.WebhookEvent;
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * F17 — cron <b>#13</b> của dự án, và là cron duy nhất của module {@code billing}, có chủ ý: H20 (scheduler pool = 1,
 * đang được dựa vào) đếm từng {@code @Scheduled}; mọi việc định kỳ của F17 đi qua MỘT method này, tuần tự:
 * <ol>
 *   <li><b>(a) Phát lại webhook chưa xử lý</b> — khuôn sweep (d) của {@code ReviewUploadJanitor}, lọc
 *       {@code provider = gateway.providerName()}. Thuần DB.</li>
 *   <li><b>(b) Chuyển trạng thái theo thời gian</b> — hết dùng thử ⇒ {@code EXPIRED} (+ {@code graceEndsAt}),
 *       huỷ đã tới cuối kỳ ⇒ {@code EXPIRED}; nhắc "sắp hết thử" trước {@code TRIAL_ENDING_DAYS} ngày, một lần.
 *       Thuần DB. Quyền dùng thực tế vốn dẫn xuất từ mốc thời gian (không đọc cột thô), nên bước này chậm một
 *       giờ cũng không khoá ai sớm — nó chỉ làm cột thô và sổ sự kiện khớp với thực tế.</li>
 *   <li><b>(c) Đối soát với cổng</b> — D8: chỉ ghi WARN, KHÔNG tự sửa. <b>Gọi mạng</b> — D10 (1): adapter áp
 *       timeout cứng; chạy CUỐI để (a)(b) không bị nó chặn; mỗi lượt tối đa {@code RECONCILE_BATCH} thuê bao.</li>
 * </ol>
 *
 * <p>Nhịp: mỗi giờ phút <b>35</b> — nhịp riêng, không đụng :05/10 phút, :15, :25 (F16 (d)), :45, và khung dọn dẹp
 * 03:00–03:50 của 12 cron trước. {@code zone = "UTC"} + {@code clock.withZone(UTC)} ghim cả giờ nổ lẫn phép trừ.
 * Mọi bước bọc try/catch ở mức TỪNG thuê bao: một dòng hỏng không kéo cả lượt.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BillingJanitor {

    /** OC E1 — tên khoá {@code ScheduledJobLock}: một lượt (a)(b)(c) trên toàn cụm (c gọi Paddle). */
    public static final String LOCK_HOURLY = "billing.janitor-hourly";

    static final int TRIAL_ENDING_DAYS = 3;
    static final String TRIAL_ENDING_EVENT = "trial_ending_notified";
    private static final int BATCH = 200;
    private static final int RECONCILE_BATCH = 100;

    private final BillingProperties properties;
    private final PaymentGateway gateway;
    private final WebhookEventRepository webhookEventRepository;
    private final PlanSubscriptionRepository subscriptionRepository;
    private final SubscriptionEventRepository eventRepository;
    private final BillingWebhookReenqueueWorker reenqueueWorker;
    private final BillingNotifier notifier;
    private final Clock clock;
    private final ScheduledJobLock jobLock;

    @Scheduled(cron = "0 35 * * * *", zone = "UTC")
    public void hourly() {
        jobLock.runExclusive(LOCK_HOURLY, () -> {
            LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
            reenqueueUnprocessedWebhooks(now);
            expireByTime(now);
            reconcileWithGateway();
        });
    }

    // ---- (a) --------------------------------------------------------------------------------------------

    /** Public để test Giai đoạn F gọi từng bước với `now` tiêm được (khuôn ReviewUploadJanitor). */
    public void reenqueueUnprocessedWebhooks(LocalDateTime now) {
        BillingProperties.Webhook config = properties.getWebhook();
        LocalDateTime notAfter = now.minusMinutes(config.getReenqueueMinAgeMinutes());
        LocalDateTime notBefore = now.minusDays(config.getReenqueueMaxAgeDays());
        String provider = gateway.providerName();

        List<WebhookEvent> stale = webhookEventRepository.findUnprocessedInWindow(provider, notAfter, notBefore);
        int republished = 0;
        for (WebhookEvent event : stale) {
            try {
                reenqueueWorker.republish(event.getId());
                republished++;
            } catch (RuntimeException e) {
                log.error("F17 janitor (a): không phát lại được webhook {}", event.getId(), e);
            }
        }
        if (republished > 0) {
            log.info("F17 janitor (a): phát lại {} webhook {} chưa xử lý (cửa sổ {}m..{}d)",
                    republished, provider, config.getReenqueueMinAgeMinutes(), config.getReenqueueMaxAgeDays());
        }
        List<WebhookEvent> deadLettered = webhookEventRepository.findPermanentlyUnprocessed(
                provider, notBefore, PageRequest.of(0, config.getDeadLetterLogLimit()));
        for (WebhookEvent event : deadLettered) {
            // KHÔNG xoá — dòng này là bằng chứng duy nhất một sự kiện TIỀN NONG đã mất hẳn (H17/H19).
            log.warn("F17 janitor (a): webhook {} {} (nhận {}) quá {} ngày vẫn chưa xử lý — THƯ CHẾT, giữ nguyên dòng",
                    provider, event.getId(), event.getReceivedAt(), config.getReenqueueMaxAgeDays());
        }
    }

    // ---- (b) --------------------------------------------------------------------------------------------

    public void expireByTime(LocalDateTime now) {
        int graceDays = properties.getGraceDays();
        cutRetainedPlans(now);
        // Hết dùng thử.
        for (PlanSubscription s : subscriptionRepository.findByStatusAndTrialEndsAtBefore(
                SubscriptionStatus.TRIALING, now, PageRequest.of(0, BATCH))) {
            try {
                s.setGraceEndsAt(s.getTrialEndsAt().plusDays(graceDays));
                transition(s, SubscriptionStatus.EXPIRED, "trial_expired", now);
            } catch (RuntimeException e) {
                log.error("F17 janitor (b): không chuyển được thuê bao {} sang EXPIRED (hết thử)", s.getId(), e);
            }
        }
        // Huỷ đã tới cuối kỳ (D9 huỷ cuối kỳ; thử/code đã huỷ nội bộ).
        for (PlanSubscription s : subscriptionRepository.findByStatusInAndCurrentPeriodEndBefore(
                List.of(SubscriptionStatus.CANCELED), now, PageRequest.of(0, BATCH))) {
            try {
                s.setGraceEndsAt(s.getCurrentPeriodEnd().plusDays(graceDays));
                transition(s, SubscriptionStatus.EXPIRED, "period_ended", now);
            } catch (RuntimeException e) {
                log.error("F17 janitor (b): không chuyển được thuê bao {} sang EXPIRED (cuối kỳ)", s.getId(), e);
            }
        }
        // Nhắc "sắp hết thử" — một lần, trước TRIAL_ENDING_DAYS ngày (D9: thông báo duy nhất của kỳ thử).
        for (PlanSubscription s : subscriptionRepository.findByStatusAndTrialEndsAtBefore(
                SubscriptionStatus.TRIALING, now.plusDays(TRIAL_ENDING_DAYS), PageRequest.of(0, BATCH))) {
            try {
                if (s.getTrialEndsAt() == null || !s.getTrialEndsAt().isAfter(now)
                        || eventRepository.existsBySubscriptionIdAndType(s.getId(), TRIAL_ENDING_EVENT)) {
                    continue;
                }
                int daysLeft = (int) Math.max(1, Duration.between(now, s.getTrialEndsAt()).toDays());
                notifier.notifyTrialEnding(s, daysLeft);
                eventRepository.save(SubscriptionEvent.builder()
                        .subscriptionId(s.getId()).profileId(s.getOwnerProfileId()).type(TRIAL_ENDING_EVENT)
                        .fromStatus(s.getStatus()).toStatus(s.getStatus()).source(SubscriptionEventSource.SYSTEM)
                        .note("daysLeft=" + daysLeft).occurredAt(now).build());
            } catch (RuntimeException e) {
                log.error("F17 janitor (b): không gửi được nhắc hết thử cho {}", s.getId(), e);
            }
        }
    }

    /**
     * <h2>H24 — cắt quyền "gói cũ" đúng mốc, KHÔNG chờ webhook Paddle</h2>
     *
     * Sau một lượt xuống gói, khách giữ quyền gói cũ tới hết kỳ đã trả tiền
     * ({@code PlanSubscription.effectivePlanFrom}). Tới mốc đó phải cắt.
     *
     * <p><b>Vì sao là cron chứ không phải webhook:</b> phía Paddle mọi việc đã xong ngay lúc khách bấm —
     * items đổi, tiền bù trừ vào hoá đơn kỳ sau. Sẽ KHÔNG có sự kiện nào bắn vào mốc hết hạn quyền, vì đó là
     * một khái niệm chỉ tồn tại bên mình. Treo nó vào webhook là treo vào một thứ không bao giờ tới.
     *
     * <p>Chỉ xoá hai cột; {@code planCode} không đụng tới — nó đã đúng bằng gói bên cổng từ lúc webhook về.
     */
    private void cutRetainedPlans(LocalDateTime now) {
        List<PlanSubscription> due = subscriptionRepository.findByEffectivePlanFromBefore(now);
        for (PlanSubscription s : due) {
            log.info("F17 H24: hết hạn giữ quyền — {} thôi tính theo gói {} , từ giờ theo gói {} (mốc {})",
                    s.getId(), s.getRetainedPlanCode(), s.getPlanCode(), s.getEffectivePlanFrom());
            s.setRetainedPlanCode(null);
            s.setEffectivePlanFrom(null);
            subscriptionRepository.save(s);
        }
        if (!due.isEmpty()) {
            log.info("F17 janitor (b): cắt quyền giữ lại của {} thuê bao", due.size());
        }
    }

    private void transition(PlanSubscription s, SubscriptionStatus to, String type, LocalDateTime now) {
        SubscriptionStatus from = s.getStatus();
        s.setStatus(to);
        subscriptionRepository.save(s);
        eventRepository.save(SubscriptionEvent.builder()
                .subscriptionId(s.getId()).profileId(s.getOwnerProfileId()).type(type)
                .fromStatus(from).toStatus(to).source(SubscriptionEventSource.SYSTEM).occurredAt(now).build());
        log.info("F17 janitor (b): thuê bao {} {} → {} ({})", s.getId(), from, to, type);
    }

    // ---- (c) --------------------------------------------------------------------------------------------

    public void reconcileWithGateway() {
        List<PlanSubscription> withGatewayId = subscriptionRepository
                .findByPaddleSubscriptionIdIsNotNull(PageRequest.of(0, RECONCILE_BATCH));
        int mismatches = 0;
        for (PlanSubscription s : withGatewayId) {
            try {
                Optional<GatewaySubscriptionSnapshot> remote = gateway.fetchSubscription(s.getPaddleSubscriptionId());
                if (remote.isEmpty()) {
                    log.warn("F17 janitor (c): cổng {} không biết subscription {} của thuê bao {} — KHÔNG tự sửa",
                            gateway.providerName(), s.getPaddleSubscriptionId(), s.getId());
                    mismatches++;
                    continue;
                }
                SubscriptionStatus mapped = mapRemote(remote.get().status());
                boolean statusDiffers = mapped != null && mapped != s.getStatus();
                boolean periodDiffers = remote.get().currentPeriodEnd() != null && s.getCurrentPeriodEnd() != null
                        && !remote.get().currentPeriodEnd().equals(s.getCurrentPeriodEnd());
                if (statusDiffers || periodDiffers) {
                    log.warn("F17 janitor (c): LỆCH thuê bao {} — DB status={} periodEnd={} | cổng status='{}' periodEnd={} — "
                                    + "KHÔNG tự sửa (D8), xử lý tay",
                            s.getId(), s.getStatus(), s.getCurrentPeriodEnd(), remote.get().status(),
                            remote.get().currentPeriodEnd());
                    mismatches++;
                }
            } catch (RuntimeException e) {
                // Timeout/lỗi mạng: bỏ lượt cho thuê bao này — D10 (1); D8 là "chỉ log" nên không mất gì.
                log.warn("F17 janitor (c): bỏ lượt đối soát thuê bao {} — {}", s.getId(), e.toString());
            }
        }
        if (mismatches > 0) {
            log.warn("F17 janitor (c): {} thuê bao lệch với cổng {} trong {} kiểm tra", mismatches,
                    gateway.providerName(), withGatewayId.size());
        }
    }

    private static SubscriptionStatus mapRemote(String status) {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case "active" -> SubscriptionStatus.ACTIVE;
            case "trialing" -> SubscriptionStatus.TRIALING;
            case "past_due", "paused" -> SubscriptionStatus.PAST_DUE;
            case "canceled" -> SubscriptionStatus.CANCELED;
            default -> null;
        };
    }
}
