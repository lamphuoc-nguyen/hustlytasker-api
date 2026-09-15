package xyz.hustlytasker.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.task.entity.PricingRule;

import java.util.List;
import java.util.Optional;

/**
 * AF G2 — {@code PricingRule} (D-AF-28). Mọi finder đều lọc {@code workspaceId} ({@code WorkspaceScopedRepositoryTest}); tìm theo id
 * cũng đi kèm workspace đường dẫn để id lạ và id của workspace khác cho cùng một 404 (G3-IDOR).
 */
@Repository
public interface PricingRuleRepository extends JpaRepository<PricingRule, String> {

    /** Thứ tự hệ cũ: default trước, rồi {@code sortOrder}, rồi cũ trước ({@code pricing-rule-actions.ts listPricingRules}). */
    List<PricingRule> findByWorkspaceIdOrderByIsDefaultDescSortOrderAscCreatedAtAsc(String workspaceId);

    Optional<PricingRule> findByIdAndWorkspaceId(String id, String workspaceId);

    /**
     * D-AF-32: bỏ cờ default của mọi rule khác trong workspace, trong CÙNG transaction với lượt đặt default mới. Partial unique
     * index V27 là backstop cho hai lượt song song. {@code clearAutomatically} để entity đã nạp trong cùng persistence context không
     * giữ cờ cũ.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PricingRule r SET r.isDefault = false WHERE r.workspaceId = :workspaceId AND r.isDefault = true AND r.id <> :keepId")
    int clearOtherDefaults(@Param("workspaceId") String workspaceId, @Param("keepId") String keepId);
}
