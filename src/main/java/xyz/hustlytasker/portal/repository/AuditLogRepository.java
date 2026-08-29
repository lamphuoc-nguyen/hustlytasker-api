package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.AuditLog;

import java.util.List;

/**
 * Read-only theo thiết kế — xem javadoc {@link AuditLog}. Không khai báo bất kỳ phương thức ghi nào; nếu một
 * caller trong tương lai cần ghi thật vào {@code AuditLog}, đó là một quyết định phạm vi riêng (F11
 * checklist §1 A1), không phải một bổ sung âm thầm vào interface này.
 */
@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    /** {@code getTaskActivityFeed} — lọc cả {@code workspaceId} lẫn {@code targetId}, không tin riêng
     * {@code targetId} (cùng kỷ luật phòng-thủ-hai-lớp mà {@code casClaim}/{@code TaskAccessGuard} đã lập). */
    List<AuditLog> findByWorkspaceIdAndTargetTypeAndTargetIdOrderByCreatedAtAsc(
            String workspaceId, String targetType, String targetId);
}
