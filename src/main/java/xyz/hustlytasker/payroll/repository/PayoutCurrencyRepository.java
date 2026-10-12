package xyz.hustlytasker.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;

import java.util.List;
import java.util.Optional;

@Repository
public interface PayoutCurrencyRepository extends JpaRepository<PayoutCurrency, String> {

    /** Every member's choice in one workspace — members without a row are paid in dong. */
    List<PayoutCurrency> findByWorkspaceId(String workspaceId);

    Optional<PayoutCurrency> findByWorkspaceIdAndUserId(String workspaceId, String userId);
}
