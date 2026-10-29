package xyz.hustlytasker.billing.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.billing.entity.GatewayTransaction;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.SubscriptionEvent;
import xyz.hustlytasker.billing.entity.SubscriptionEventSource;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.gateway.GatewayEvent;
import xyz.hustlytasker.billing.gateway.PaddleEventPayload;
import xyz.hustlytasker.billing.gateway.PaymentGateway;
import xyz.hustlytasker.billing.repository.GatewayTransactionRepository;
import java.util.List;
import java.util.Map;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.gateway.GatewayPrice;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionGatewayHistoryRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.repository.SubscriptionEventRepository;
import xyz.hustlytasker.billing.service.BillingNotifier;
import xyz.hustlytasker.billing.service.SubscriptionLifecycleService;
import xyz.hustlytasker.webhook.entity.WebhookEvent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * §4 — máy trạng thái, nửa WEBHOOK. Mỗi lần đổi {@code status} ghi một {@code SubscriptionEvent}
 * ({@code source = WEBHOOK}, mang {@code webhookEventId}); thuê bao được nạp bằng {@code SELECT … FOR UPDATE}
 * (N72, B2): hai webhook cùng thuê bao chạy song song thì lượt sau CHỜ lượt trước commit rồi áp lên bản mới — không còn
 * va {@code OptimisticLock} rồi nằm chờ sweep. {@code @Version} giữ làm hàng rào thứ hai; sự kiện {@code subscription.*}
 * cũ hơn sự kiện đã áp được ack mà không áp (B3, {@code lastEventOccurredAt}). Nửa còn lại (nhập code, override, cron hết hạn) ở {@code SubscriptionServiceImpl} /
 * {@code BillingAdminServiceImpl} / {@code BillingJanitor} với {@code source} tương ứng.
 *
 * <p>Ánh xạ trạng thái Paddle → ta: {@code trialing→TRIALING}, {@code active→ACTIVE}, {@code past_due→PAST_DUE},
 * {@code paused→PAST_DUE} (khách không mất quyền tới hết kỳ; ghi note), {@code canceled→CANCELED}. Sự kiện không
 * quen ⇒ ack (trả {@code true}) kèm log INFO — Paddle chỉ gửi loại đã đăng ký ở dashboard, một loại lạ là lỗi cấu
 * hình, không phải việc để re-enqueue vô hạn.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionLifecycleServiceImpl implements SubscriptionLifecycleService {

    private final PlanSubscriptionRepository subscriptionRepository;
    private final PlanSubscriptionGatewayHistoryRepository gatewayHistoryRepository;
    private final SubscriptionEventRepository eventRepository;
    private final GatewayTransactionRepository transactionRepository;
    private final PaymentGateway gateway;
    private final PlanRepository planRepository;
    private final BillingNotifier notifier;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Override
    @Transactional
    public boolean applyGatewayEvent(GatewayEvent event, WebhookEvent ledgerRow) {
        PaddleEventPayload p = PaddleEventPayload.parse(objectMapper, ledgerRow.getPayload());
        if (p.isTransactionEvent()) {
            return applyTransaction(event, p);
        }
        if (p.isSubscriptionEvent()) {
            return applySubscription(event, p);
        }
        if (event.type() != null && event.type().startsWith("price.")) {
            return applyPriceChange(event, p);
        }
        log.info("F17: bỏ qua sự kiện {} ({}) — không thuộc subscription.*/transaction.*/price.*",
                event.type(), event.id());
        return true;
    }

    /**
     * Gói (và số ghế) của thuê bao lấy từ <b>{@code items[].price.id}</b>, KHÔNG lấy từ {@code custom_data}.
     *
     * <h2>Vì sao — một lỗi đã đo được trên sandbox thật, 2026-09-10</h2>
     * {@code custom_data} ghi một lần lúc tạo checkout; {@code changePlan} PATCH mỗi {@code items} nên Paddle
     * <b>không bao giờ cập nhật</b> nó. Hệ quả đã quan sát: sau khi nâng STUDIO→AGENCY, chính webhook
     * {@code subscription.updated} của lượt nâng đó mang {@code custom_data.planCode = STUDIO} kèm
     * {@code items} = giá AGENCY. Bản cũ đọc custom_data ⇒ <b>ghi đè ngược gói về STUDIO vài giây sau khi
     * khách nâng gói</b> — khách trả tiền AGENCY, quota chặn theo STUDIO, và response của API vẫn trả AGENCY
     * nên không ai thấy. 16 test stub của C2 không thể bắt: stub tự dựng custom_data nên hai bên luôn khớp.
     *
     * <p>Id giá nay nằm trong bảng {@code Plan} ({@code V20}) nên tra ngược được. Không tra ra gói nào ⇒
     * GIỮ NGUYÊN gói cũ và log ERROR: thà cũ còn hơn đoán sai, và dòng log là thứ duy nhất báo rằng catalog
     * Paddle đã trôi khỏi những gì DB biết.
     */
    private void applyPlanFromItems(PlanSubscription s, PaddleEventPayload p, GatewayEvent event) {
        if (p.itemQuantities().isEmpty()) {
            // Không có items (transaction.*, hoặc payload cũ) ⇒ lùi về custom_data. Nó CHỈ sai khi gói đã đổi
            // sau lúc checkout; ở những sự kiện không mang items thì nó vẫn là thông tin duy nhất có.
            applyPlanFromCustomData(s, p, event);
            return;
        }
        List<Plan> plans = planRepository.findAll();
        Plan matched = null;
        int seats = 0;
        for (Map.Entry<String, Integer> item : p.itemQuantities().entrySet()) {
            String priceId = item.getKey();
            for (Plan plan : plans) {
                if (priceId.equals(plan.getPaddlePriceIdMonth()) || priceId.equals(plan.getPaddlePriceIdYear())) {
                    matched = plan;
                    s.setBillingInterval(priceId.equals(plan.getPaddlePriceIdYear())
                            ? BillingInterval.YEAR : BillingInterval.MONTH);
                } else if (priceId.equals(plan.getPaddleSeatPriceIdMonth())
                        || priceId.equals(plan.getPaddleSeatPriceIdYear())) {
                    seats = item.getValue() == null ? 0 : item.getValue();
                }
            }
        }
        if (matched == null) {
            // Catalog Paddle đã trôi khỏi những gì bảng Plan biết (gói chưa nối id giá, hoặc price bị đổi).
            log.error("F17: {} mang các dòng giá {} không khớp gói nào trong bảng Plan — lùi về custom_data cho {}",
                    event.type(), p.itemQuantities().keySet(), s.getId());
            applyPlanFromCustomData(s, p, event);
            return;
        }
        if (matched.getCode() != s.getPlanCode() || seats != nz(s.getPurchasedSeats())) {
            log.info("F17: {} đổi gói của {} theo id giá: {}+{} ghế → {}+{} ghế", event.type(), s.getId(),
                    s.getPlanCode(), nz(s.getPurchasedSeats()), matched.getCode(), seats);
        }
        s.setPlanCode(matched.getCode());
        s.setPurchasedSeats(seats);
    }

    /** Đường lùi: chỉ dùng khi sự kiện không mang {@code items} — xem cảnh báo ở {@link #applyPlanFromItems}. */
    private void applyPlanFromCustomData(PlanSubscription s, PaddleEventPayload p, GatewayEvent event) {
        if (p.planCode() == null) {
            return;
        }
        try {
            s.setPlanCode(PlanCode.valueOf(p.planCode()));
        } catch (IllegalArgumentException e) {
            log.error("F17: custom_data.planCode '{}' không hợp lệ trên {} — giữ gói cũ", p.planCode(), event.id());
        }
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    // ---- price.* ---------------------------------------------------------------------------------------

    /**
     * Giá đổi bên Paddle ⇒ chép số mới về bảng {@code Plan} (chốt 2026-09-10: Paddle là nguồn sự thật của
     * tiền, bảng này là bản sao).
     *
     * <p>Cố ý ĐỌC LẠI bằng {@code fetchPrice} thay vì tin số trong payload: payload là ảnh chụp lúc sự
     * kiện bắn, còn webhook có thể tới trễ hoặc tới sai thứ tự, và một bản sao lệch lại đúng là thứ tính
     * năng này sinh ra để tránh. Một lượt gọi mạng cho một sự kiện hiếm là cái giá rẻ.
     *
     * <p>Price id không thuộc gói nào ⇒ ack và bỏ qua: catalog Paddle có thể chứa dòng giá của thứ khác.
     */
    private boolean applyPriceChange(GatewayEvent event, PaddleEventPayload p) {
        String priceId = p.dataId();
        if (priceId == null) {
            log.warn("F17: {} ({}) không có data.id — ack", event.type(), event.id());
            return true;
        }
        Optional<Plan> owner = planRepository.findAll().stream()
                .filter(pl -> priceId.equals(pl.getPaddlePriceIdMonth()) || priceId.equals(pl.getPaddlePriceIdYear())
                        || priceId.equals(pl.getPaddleSeatPriceIdMonth())
                        || priceId.equals(pl.getPaddleSeatPriceIdYear()))
                .findFirst();
        if (owner.isEmpty()) {
            log.info("F17: price {} ({}) không thuộc gói nào — bỏ qua", priceId, event.type());
            return true;
        }
        Plan plan = owner.get();
        Optional<GatewayPrice> fresh = gateway.fetchPrice(priceId);
        if (fresh.isEmpty()) {
            // Giá bị archive/xoá bên Paddle. KHÔNG tự gỡ id khỏi gói: gỡ đi thì checkout gói đó chết im lặng
            // vào lần bán tiếp theo. Để nguyên + WARN để đối soát (c) và admin còn thấy.
            log.warn("F17: price {} của gói {} không đọc lại được — giá trong DB giữ nguyên, cần admin xem lại",
                    priceId, plan.getCode());
            return true;
        }
        GatewayPrice price = fresh.get();
        BigDecimal old;
        if (priceId.equals(plan.getPaddlePriceIdMonth())) {
            old = plan.getMonthlyUsd();
            plan.setMonthlyUsd(price.amount());
        } else if (priceId.equals(plan.getPaddlePriceIdYear())) {
            old = plan.getAnnualMonthlyUsd();
            plan.setAnnualMonthlyUsd(price.amount().divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP));
        } else if (priceId.equals(plan.getPaddleSeatPriceIdMonth())) {
            old = plan.getExtraSeatUsd();
            plan.setExtraSeatUsd(price.amount());
        } else {
            // Giá ghế theo NĂM không có ô hiển thị riêng (bảng giá hiện theo tháng) — vẫn đóng dấu đồng bộ.
            old = null;
        }
        plan.setPriceSyncedAt(LocalDateTime.now(clock));
        planRepository.save(plan);
        log.info("F17: đồng bộ giá gói {} từ {} — price {} {} {} (trước: {})", plan.getCode(), event.type(),
                priceId, price.amount(), price.currency(), old);
        return true;
    }

    // ---- transaction.* ---------------------------------------------------------------------------------

    private boolean applyTransaction(GatewayEvent event, PaddleEventPayload p) {
        if (p.dataId() == null) {
            log.warn("F17: transaction event {} không có data.id — ack, không ghi sổ tiền", event.id());
            return true;
        }
        Optional<PlanSubscription> sub = resolve(p);
        boolean completed = "transaction.completed".equals(event.type());
        boolean failed = "transaction.payment_failed".equals(event.type());
        if (!completed && !failed) {
            log.info("F17: bỏ qua {} ({})", event.type(), event.id());
            return true;
        }
        if (!transactionRepository.existsByProviderAndProviderTransactionId(gateway.providerName(), p.dataId())) {
            transactionRepository.save(GatewayTransaction.builder()
                    .provider(gateway.providerName()).providerTransactionId(p.dataId())
                    .subscriptionId(sub.map(PlanSubscription::getId).orElse(null))
                    .profileId(sub.map(PlanSubscription::getOwnerProfileId).orElse(null))
                    .amount(p.amount()).currency(p.currencyCode() == null ? "VND" : p.currencyCode().toUpperCase())
                    .status(completed ? GatewayTransaction.STATUS_COMPLETED : GatewayTransaction.STATUS_FAILED)
                    .occurredAt(event.occurredAt())
                    .matchedAt(sub.isPresent() ? LocalDateTime.now(clock) : null)
                    .rawPayload(objectMapper.writeValueAsString(objectMapper.readTree(ledgerPayloadOf(p, event))))
                    .createdAt(LocalDateTime.now(clock))
                    .build());
        } else if (completed) {
            // N80 (D5): Paddle thu lại trên cùng txn_ ⇒ lần thử lại thành công lật dòng FAILED → COMPLETED. Một chiều: một
            // payment_failed tới muộn không bao giờ đưa COMPLETED về FAILED (nhánh failed không ghi gì vào dòng đã có).
            transactionRepository.markCompletedIfFailed(gateway.providerName(), p.dataId(),
                    event.occurredAt() != null ? event.occurredAt() : LocalDateTime.now(clock));
        }
        if (sub.isEmpty()) {
            log.warn("F17: giao dịch {} {} không khớp thuê bao nào — đã ghi sổ tiền chờ đối chiếu tay",
                    gateway.providerName(), p.dataId());
            return true;
        }
        PlanSubscription s = sub.get();
        // N80 (D2/D6, V105): Paddle không bảo đảm thứ tự. transaction.* chỉ đổi trạng thái khi xảy ra SAU mọi sự kiện đã áp —
        // cả subscription.* (lastEventOccurredAt) lẫn transaction.* (lastPaymentEventOccurredAt). Bằng nhau cũng không đổi:
        // trạng thái đã do một sự kiện cùng thời điểm áp. Sổ tiền ở trên đã ghi đủ, chỉ trạng thái + thư bị bỏ.
        LocalDateTime occurredAt = event.occurredAt();
        LocalDateTime newest = latest(s.getLastEventOccurredAt(), s.getLastPaymentEventOccurredAt());
        if (occurredAt == null) {
            log.warn("F17: {} ({}) không có occurred_at — coi như mới nhất, áp như cũ", event.type(), event.id());
        } else if (newest != null && !occurredAt.isAfter(newest)) {
            log.warn("F17: {} ({}) xảy ra lúc {} — không mới hơn sự kiện đã áp ({}) của {} ⇒ ack, ghi sổ, không đổi trạng thái",
                    event.type(), event.id(), occurredAt, newest, s.getId());
            if (completed) {
                attachGatewayIds(s, p);
                subscriptionRepository.save(s);
            }
            return true;
        }
        if (occurredAt != null) {
            s.setLastPaymentEventOccurredAt(occurredAt);
        }
        if (completed) {
            attachGatewayIds(s, p);
            if (s.getStatus() == SubscriptionStatus.PENDING || s.getStatus() == SubscriptionStatus.PAST_DUE
                    || s.getStatus() == SubscriptionStatus.TRIALING || s.getStatus() == SubscriptionStatus.EXPIRED) {
                if (p.periodStart() != null) {
                    s.setCurrentPeriodStart(p.periodStart());
                }
                if (p.periodEnd() != null) {
                    s.setCurrentPeriodEnd(p.periodEnd());
                }
                s.setGraceEndsAt(null);
                transition(s, SubscriptionStatus.ACTIVE, event, "payment_completed", null);
            } else {
                subscriptionRepository.save(s);
            }
        } else {
            // N80 (D6): thư chỉ gửi khi trạng thái thật sự chuyển sang PAST_DUE — subscription.past_due của cùng lượt dunning
            // có thể đã chuyển và gửi thư trước.
            boolean wasPastDue = s.getStatus() == SubscriptionStatus.PAST_DUE;
            transition(s, SubscriptionStatus.PAST_DUE, event, "payment_failed", null);
            if (!wasPastDue) {
                notifier.notifyPaymentFailed(s);
            }
        }
        return true;
    }

    private static LocalDateTime latest(LocalDateTime a, LocalDateTime b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAfter(b) ? a : b;
    }

    // ---- subscription.* --------------------------------------------------------------------------------

    private boolean applySubscription(GatewayEvent event, PaddleEventPayload p) {
        Optional<PlanSubscription> sub = resolve(p);
        if (sub.isEmpty()) {
            log.warn("F17: {} ({}) trỏ tới subscription {} không có trong DB — ack. Nếu đây là thuê bao thật thì "
                    + "custom_data.subscriptionId đã không được đặt lúc checkout (C2).", event.type(), event.id(),
                    p.gatewaySubscriptionId());
            return true;
        }
        PlanSubscription s = sub.get();
        // N72 (B3, V102): Paddle không bảo đảm thứ tự. Sự kiện subscription.* xảy ra TRƯỚC sự kiện đã áp gần nhất là ảnh
        // chụp cũ — áp nó là kéo trạng thái lùi (đo được: updated/active tới trễ kéo CANCELED về ACTIVE). Ack, không áp.
        // Bằng nhau thì vẫn áp (Paddle có thể đóng dấu hai sự kiện cùng thời điểm; áp lại cùng ảnh chụp là vô hại).
        LocalDateTime occurredAt = event.occurredAt();
        if (occurredAt != null && s.getLastEventOccurredAt() != null && occurredAt.isBefore(s.getLastEventOccurredAt())) {
            log.warn("F17: {} ({}) xảy ra lúc {} — cũ hơn sự kiện subscription.* đã áp ({}) của {} ⇒ ack, không áp",
                    event.type(), event.id(), occurredAt, s.getLastEventOccurredAt(), s.getId());
            return true;
        }
        if (occurredAt != null) {
            s.setLastEventOccurredAt(occurredAt);
        }
        attachGatewayIds(s, p);
        if (p.periodStart() != null) {
            s.setCurrentPeriodStart(p.periodStart());
        }
        if (p.periodEnd() != null) {
            s.setCurrentPeriodEnd(p.periodEnd());
        }
        applyPlanFromItems(s, p, event);
        String note = null;
        SubscriptionStatus target = switch (event.type()) {
            case "subscription.canceled" -> {
                s.setCanceledAt(p.canceledAt() != null ? p.canceledAt() : event.occurredAt());
                yield SubscriptionStatus.CANCELED;
            }
            case "subscription.past_due" -> SubscriptionStatus.PAST_DUE;
            case "subscription.paused" -> {
                note = "paddle:paused";
                yield SubscriptionStatus.PAST_DUE;
            }
            case "subscription.trialing" -> SubscriptionStatus.TRIALING;
            case "subscription.created", "subscription.activated", "subscription.updated", "subscription.resumed" ->
                    mapStatus(p.status(), s.getStatus());
            default -> {
                log.info("F17: bỏ qua {} ({})", event.type(), event.id());
                yield null;
            }
        };
        if (target == null) {
            subscriptionRepository.save(s);
            return true;
        }
        if (p.cancelScheduled() && s.getCanceledAt() == null) {
            s.setCanceledAt(event.occurredAt());
            note = note == null ? "paddle:cancel_scheduled" : note + ";cancel_scheduled";
        }
        if (target == SubscriptionStatus.ACTIVE || target == SubscriptionStatus.TRIALING) {
            s.setGraceEndsAt(null);
        }
        boolean wasPastDue = s.getStatus() == SubscriptionStatus.PAST_DUE;
        transition(s, target, event, event.type().substring("subscription.".length()), note);
        if (target == SubscriptionStatus.PAST_DUE && !wasPastDue) {
            notifier.notifyPaymentFailed(s);
        }
        return true;
    }

    private static SubscriptionStatus mapStatus(String paddleStatus, SubscriptionStatus current) {
        if (paddleStatus == null) {
            return current;
        }
        return switch (paddleStatus) {
            case "active" -> SubscriptionStatus.ACTIVE;
            case "trialing" -> SubscriptionStatus.TRIALING;
            case "past_due", "paused" -> SubscriptionStatus.PAST_DUE;
            case "canceled" -> SubscriptionStatus.CANCELED;
            default -> current;
        };
    }

    /**
     * OC A1 (OPEN_ITEMS N47-2): id Paddle của sự kiện THẮNG {@code custom_data.subscriptionId}.
     *
     * <p>{@code custom_data} do trình duyệt đưa vào lúc mở checkout Paddle.js — không có gì bảo đảm khách không tự đặt
     * {@code subscriptionId} của người khác. Bản cũ tra custom_data trước ⇒ {@code subscription.canceled} (hoặc
     * {@code transaction.payment_failed}) của thuê bao Paddle CỦA KẺ KHÁC huỷ / đẩy PAST_DUE / đổi gói của nạn nhân.
     * Luật mới:
     * <ol>
     *   <li>Sự kiện mang id Paddle đã gắn cho một thuê bao ⇒ đó là đích, custom_data bị bỏ qua.</li>
     *   <li>Không khớp id Paddle nào ⇒ mới dùng custom_data — đây là đường của checkout ĐẦU TIÊN, lúc thuê bao còn
     *       PENDING chưa gắn id.</li>
     *   <li>Thuê bao custom_data trỏ tới đã gắn một id Paddle KHÁC (hoặc sự kiện không mang id nào trong khi thuê bao đã
     *       gắn) ⇒ không khớp, WARN. Giao dịch vẫn ghi sổ chờ đối chiếu tay ở {@link #applyTransaction}.</li>
     * </ol>
     * Còn lại (chấp nhận): thuê bao PENDING chưa gắn id vẫn nhận được sự kiện đầu tiên mang custom_data của nó — cần đúng
     * UUID của một checkout đang chờ; chủ dự án xác minh ở G8 xem Paddle.js có cho khách tự đặt {@code customData} không.
     */
    // N72 (B2): cả hai đường tra đều KHOÁ dòng (SELECT … FOR UPDATE) — sự kiện thứ hai của cùng thuê bao chờ sự kiện đầu
    // commit rồi đọc bản mới, không va @Version. Kể cả thuê bao PENDING chưa gắn id: tra theo id Paddle chưa thấy (chưa
    // commit) thì rơi xuống tra custom_data, cũng khoá, và lúc được khoá thì id Paddle đã gắn ⇒ luật 3 bên dưới vẫn khớp.
    private Optional<PlanSubscription> resolve(PaddleEventPayload p) {
        String gatewayId = p.gatewaySubscriptionId();
        // N71 (C4, V103): id Paddle đã bị gỡ khi khách huỷ hẳn rồi mua lại ⇒ sự kiện trễ của thuê bao CŨ. Không khớp với bất
        // kỳ thuê bao nào — kể cả qua custom_data, vốn vẫn trỏ đúng bản ghi (nay đang gắn sub_ mới hoặc chờ nó). transaction.*
        // của nó vẫn vào sổ tiền dạng chưa khớp ở applyTransaction.
        if (gatewayId != null && gatewayHistoryRepository.existsById(gatewayId)) {
            log.warn("F17: {} mang Paddle {} — id đã gỡ khỏi thuê bao (mua lại sau khi huỷ hẳn) ⇒ sự kiện trễ của thuê bao cũ, bỏ qua",
                    p.eventType(), gatewayId);
            return Optional.empty();
        }
        if (gatewayId != null) {
            Optional<PlanSubscription> byGateway = subscriptionRepository.findByPaddleSubscriptionIdForUpdate(gatewayId);
            if (byGateway.isPresent()) {
                return byGateway;
            }
        }
        if (p.ourSubscriptionId() == null) {
            return Optional.empty();
        }
        Optional<PlanSubscription> byOurs = subscriptionRepository.findByIdForUpdate(p.ourSubscriptionId());
        if (byOurs.isPresent() && byOurs.get().getPaddleSubscriptionId() != null
                && !byOurs.get().getPaddleSubscriptionId().equals(gatewayId)) {
            log.warn("F17: {} mang custom_data.subscriptionId={} nhưng thuê bao đó đã gắn Paddle {} (sự kiện: {}) — bỏ qua",
                    p.eventType(), p.ourSubscriptionId(), byOurs.get().getPaddleSubscriptionId(), gatewayId);
            return Optional.empty();
        }
        return byOurs;
    }

    private static void attachGatewayIds(PlanSubscription s, PaddleEventPayload p) {
        if (p.gatewaySubscriptionId() != null && s.getPaddleSubscriptionId() == null) {
            s.setPaddleSubscriptionId(p.gatewaySubscriptionId());
        }
        if (p.customerId() != null && s.getPaddleCustomerId() == null) {
            s.setPaddleCustomerId(p.customerId());
        }
    }

    /** Đổi status (nếu khác) + ghi SubscriptionEvent. Luôn save để các cột phụ (period, ids) được ghi kể cả khi status giữ nguyên. */
    private void transition(PlanSubscription s, SubscriptionStatus target, GatewayEvent event, String type, String note) {
        SubscriptionStatus from = s.getStatus();
        s.setStatus(target);
        subscriptionRepository.save(s);
        eventRepository.save(SubscriptionEvent.builder()
                .subscriptionId(s.getId()).profileId(s.getOwnerProfileId())
                .type(type).fromStatus(from).toStatus(target)
                .source(SubscriptionEventSource.WEBHOOK).webhookEventId(event.id()).note(note)
                .occurredAt(event.occurredAt() != null ? event.occurredAt() : LocalDateTime.now(clock))
                .build());
        if (from != target) {
            log.info("F17: thuê bao {} {} → {} ({} {})", s.getId(), from, target, event.type(), event.id());
        }
    }

    private static String ledgerPayloadOf(PaddleEventPayload p, GatewayEvent event) {
        // rawPayload của GatewayTransaction là bản rút gọn có cấu trúc — body đầy đủ vẫn ở WebhookEvent.payload.
        return "{\"eventId\":\"" + event.id() + "\",\"eventType\":\"" + event.type() + "\",\"transactionId\":\""
                + p.dataId() + "\",\"subscriptionId\":" + (p.gatewaySubscriptionId() == null ? "null" : "\"" + p.gatewaySubscriptionId() + "\"")
                + ",\"currency\":" + (p.currencyCode() == null ? "null" : "\"" + p.currencyCode() + "\"")
                + ",\"totalMinorUnits\":" + (p.totalMinorUnits() == null ? "null" : "\"" + p.totalMinorUnits() + "\"") + "}";
    }
}
