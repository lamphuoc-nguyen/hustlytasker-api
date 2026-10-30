package xyz.hustlytasker.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.billing.entity.PlanSubscriptionGatewayHistory;

/** C2 ({@code V103}) — khoá chính là id Paddle, nên "id này đã bị gỡ chưa" là {@code existsById}. */
@Repository
public interface PlanSubscriptionGatewayHistoryRepository extends JpaRepository<PlanSubscriptionGatewayHistory, String> {
}
