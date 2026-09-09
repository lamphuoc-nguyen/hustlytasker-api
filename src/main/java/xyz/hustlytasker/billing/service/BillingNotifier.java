package xyz.hustlytasker.billing.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.CreateNotificationParams;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;

import java.util.List;
import java.util.Set;

/**
 * D9 — đúng HAI thông báo, gửi cho mọi OWNER của profile sở hữu gói (CLIENT/USER không nhận thư tiền nong).
 * Gia hạn thành công: im lặng. Cả hai loại vượt giờ im lặng + digest và không có link huỷ đăng ký — cấu hình ở
 * {@code NotificationBypassConfig} (module notification), không phải ở đây.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BillingNotifier {

    private final NotificationActionsService notificationActionsService;
    private final ProfileAccessRepository profileAccessRepository;

    public void notifyTrialEnding(PlanSubscription sub, int daysLeft) {
        send(sub, NotificationType.BILLING_TRIAL_ENDING,
                "Kỳ dùng thử sắp kết thúc",
                "Kỳ dùng thử gói " + sub.getPlanCode() + " của tổ chức còn " + daysLeft
                        + " ngày. Chọn gói trong mục \"Gói cước\" để không bị gián đoạn.");
    }

    public void notifyPaymentFailed(PlanSubscription sub) {
        send(sub, NotificationType.BILLING_PAYMENT_FAILED,
                "Thu tiền gói cước không thành công",
                "Lần thu tiền gần nhất cho gói " + sub.getPlanCode()
                        + " bị từ chối. Cập nhật thẻ trong mục \"Gói cước\" — cổng sẽ tự thử lại.");
    }

    private void send(PlanSubscription sub, NotificationType type, String title, String body) {
        List<String> ownerIds = profileAccessRepository
                .findByProfileIdAndRoleIn(sub.getOwnerProfileId(), Set.of(ProfileRole.OWNER))
                .stream().map(ProfileAccess::getUserId).distinct().toList();
        if (ownerIds.isEmpty()) {
            log.warn("F17: profile {} không có OWNER nào để nhận {}", sub.getOwnerProfileId(), type);
            return;
        }
        notificationActionsService.createBulkInternal(ownerIds, CreateNotificationParams.builder()
                .type(type).title(title).body(body)
                .metadata("{\"subscriptionId\":\"" + sub.getId() + "\"}")
                .build());
    }
}
