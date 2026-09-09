package xyz.hustlytasker.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;

import java.util.List;

/** Danh mục gói — đọc-only trong F17 (đổi giá đi qua migration, xem javadoc {@link Plan}). */
@Repository
public interface PlanRepository extends JpaRepository<Plan, PlanCode> {

    List<Plan> findAllByOrderBySortOrderAsc();
}
