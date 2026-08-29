package xyz.hustlytasker.notification.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.notification.entity.Notification;

// Việc "di dời package tenant.notification sang module notification" mà chỗ này từng ghi TODO(P7)
// ĐÃ XONG (F03 A6) — package tenant.notification không còn tồn tại, file này CHÍNH LÀ đích của lần dời
// đó. Đừng đọc comment cũ rồi đi dời lần nữa. Phần P7 CÒN nợ là parity đầy đủ, xem ngay dưới.
@Repository
public interface NotificationRepository extends JpaRepository<Notification, String> {
}
