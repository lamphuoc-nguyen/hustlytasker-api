package xyz.hustlytasker.tenant.notification.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.notification.entity.Notification;

// TODO(P7): di dời nguyên package xyz.hustlytasker.tenant.notification sang module notification khi P7 build.
@Repository
public interface NotificationRepository extends JpaRepository<Notification, String> {
}
