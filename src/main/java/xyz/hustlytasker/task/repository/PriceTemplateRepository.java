package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.task.entity.PriceTemplate;

import java.util.List;
import java.util.Optional;

/** AF G4 — {@code PriceTemplate} (D-AF-34). Mọi finder lọc {@code workspaceId}; xem {@link PricingRuleRepository}. */
@Repository
public interface PriceTemplateRepository extends JpaRepository<PriceTemplate, String> {

    List<PriceTemplate> findByWorkspaceIdOrderBySortOrderAscCreatedAtAsc(String workspaceId);

    Optional<PriceTemplate> findByIdAndWorkspaceId(String id, String workspaceId);

    long countByWorkspaceId(String workspaceId);

    /**
     * D-AF-34: trần 15 mẫu giá/workspace không diễn đạt được bằng constraint, nên "đếm rồi ghi" phải đứng sau một khoá theo
     * workspace — advisory lock tự nhả khi transaction commit/rollback (tiền lệ {@code PayrollLockRepository.acquireAdvisoryLock}).
     * Caller PHẢI ở trong transaction, nếu không khoá nhả ngay sau câu SELECT này và trần 15 lại đua được.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireAdvisoryLock(@Param("key") String key);
}
