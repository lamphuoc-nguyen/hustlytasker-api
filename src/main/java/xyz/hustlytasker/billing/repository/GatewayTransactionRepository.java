package xyz.hustlytasker.billing.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.billing.entity.GatewayTransaction;
import xyz.hustlytasker.common.repository.CrossProfileQuery;

import java.util.List;
import java.util.Optional;

@Repository
public interface GatewayTransactionRepository extends JpaRepository<GatewayTransaction, String> {

    Optional<GatewayTransaction> findByProviderAndProviderTransactionId(String provider, String providerTransactionId);

    boolean existsByProviderAndProviderTransactionId(String provider, String providerTransactionId);

    List<GatewayTransaction> findByProfileIdOrderByOccurredAtDesc(String profileId, Pageable pageable);

    @CrossProfileQuery("Màn 'chờ đối chiếu tay' của ADMIN hệ thống: giao dịch cổng đã nhận mà chưa khớp được thuê "
            + "bao nào (subscriptionId NULL) — theo định nghĩa không có profile để lọc.")
    List<GatewayTransaction> findBySubscriptionIdIsNullOrderByOccurredAtDesc(Pageable pageable);
}
