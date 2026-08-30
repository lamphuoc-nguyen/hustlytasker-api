package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.AuditLog;

import java.util.List;

/**
 * Không khai báo phương thức ghi tường minh nào — {@code save()} kế thừa từ {@code JpaRepository} được gọi
 * DUY NHẤT bởi {@link xyz.hustlytasker.portal.audit.AuditLogServiceImpl}, cùng module. F13 (2026-08-30, D3)
 * là caller đầu tiên viết thật, qua cổng đó chứ không phải gọi interface này trực tiếp từ module khác — xem
 * javadoc {@link AuditLog} và {@link xyz.hustlytasker.portal.audit.AuditLogService}.
 */
@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    /** {@code getTaskActivityFeed} — lọc cả {@code workspaceId} lẫn {@code targetId}, không tin riêng
     * {@code targetId} (cùng kỷ luật phòng-thủ-hai-lớp mà {@code casClaim}/{@code TaskAccessGuard} đã lập). */
    List<AuditLog> findByWorkspaceIdAndTargetTypeAndTargetIdOrderByCreatedAtAsc(
            String workspaceId, String targetType, String targetId);
}
