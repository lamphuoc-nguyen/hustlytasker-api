package xyz.hustlytasker.portal.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.portal.event.ProfileAdminNotificationEvent;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;

import java.util.List;
import java.util.Set;

/**
 * F09 D1, msg#42 {@code notifyProfileAdminsOfRequest}. Đối xứng {@code TaskAdminNotifier} của F05 nhưng ở
 * cấp PROFILE thay vì Workspace — xem javadoc {@link ProfileAdminNotificationEvent}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProfileAdminNotifier {

    private static final Set<ProfileRole> ADMIN_ROLES = Set.of(ProfileRole.OWNER, ProfileRole.ADMIN);

    private final ProfileAccessRepository profileAccessRepository;
    private final NotificationRepository notificationRepository;
    private final ApplicationEventPublisher eventPublisher;

    public void notifyAdmins(String profileId, NotificationType type, String title, String body) {
        eventPublisher.publishEvent(new ProfileAdminNotificationEvent(profileId, type, title, body));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onProfileAdminNotification(ProfileAdminNotificationEvent event) {
        try {
            List<ProfileAccess> admins = profileAccessRepository
                    .findByProfileIdAndRoleIn(event.getProfileId(), ADMIN_ROLES);

            List<Notification> notifications = admins.stream()
                    .map(a -> Notification.builder()
                            .userId(a.getUserId())
                            .type(event.getType())
                            .title(event.getTitle())
                            .body(event.getBody())
                            .actorId(null)
                            .build())
                    .toList();

            if (!notifications.isEmpty()) {
                notificationRepository.saveAll(notifications);
            }
        } catch (Exception e) {
            log.error("F09 D1: không gửi được thông báo cho profileId={} (type={})",
                    event.getProfileId(), event.getType(), e);
        }
    }
}
