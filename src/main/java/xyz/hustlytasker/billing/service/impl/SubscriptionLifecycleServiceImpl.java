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
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.repository.SubscriptionEventRepository;
import xyz.hustlytasker.billing.service.BillingNotifier;
import xyz.hustlytasker.billing.service.SubscriptionLifecycleService;
import xyz.hustlytasker.webhook.entity.WebhookEvent;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * §4 — máy trạng thái, nửa WEBHOOK. Mỗi lần đổi {@code status} ghi một {@code SubscriptionEvent}
 * ({@code source = WEBHOOK}, mang {@code webhookEventId}); CAS bằng {@code @Version} — hai webhook cùng thuê bao
 * chạy song song thì lượt sau va {@code OptimisticLock}, ném ra, dòng sổ ở lại chưa xử lý, sweep phát lại sau
 * (idempotent theo cấu tạo). Nửa còn lại (nhập code, override, cron hết hạn) ở {@code SubscriptionServiceImpl} /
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
    private final SubscriptionEventRepository eventRepository;
    private final GatewayTransactionRepository transactionRepository;
    private final PaymentGateway gateway;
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
        log.info("F17: bỏ qua sự kiện {} ({}) — không thuộc subscription.*/transaction.*", event.type(), event.id());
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
        }
        if (sub.isEmpty()) {
            log.warn("F17: giao dịch {} {} không khớp thuê bao nào — đã ghi sổ tiền chờ đối chiếu tay",
                    gateway.providerName(), p.dataId());
            return true;
        }
        PlanSubscription s = sub.get();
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
            transition(s, SubscriptionStatus.PAST_DUE, event, "payment_failed", null);
            notifier.notifyPaymentFailed(s);
        }
        return true;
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
        attachGatewayIds(s, p);
        if (p.periodStart() != null) {
            s.setCurrentPeriodStart(p.periodStart());
        }
        if (p.periodEnd() != null) {
            s.setCurrentPeriodEnd(p.periodEnd());
        }
        if (p.planCode() != null) {
            try {
                s.setPlanCode(PlanCode.valueOf(p.planCode()));
            } catch (IllegalArgumentException e) {
                log.error("F17: custom_data.planCode '{}' không hợp lệ trên {} — giữ gói cũ", p.planCode(), event.id());
            }
        }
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

    private Optional<PlanSubscription> resolve(PaddleEventPayload p) {
        if (p.ourSubscriptionId() != null) {
            Optional<PlanSubscription> byOurs = subscriptionRepository.findById(p.ourSubscriptionId());
            if (byOurs.isPresent()) {
                return byOurs;
            }
        }
        String gatewayId = p.gatewaySubscriptionId();
        return gatewayId == null ? Optional.empty() : subscriptionRepository.findByPaddleSubscriptionId(gatewayId);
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
