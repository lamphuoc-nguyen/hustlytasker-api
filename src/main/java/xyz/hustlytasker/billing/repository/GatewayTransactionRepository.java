package xyz.hustlytasker.billing.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.billing.entity.GatewayTransaction;
import xyz.hustlytasker.common.repository.CrossProfileQuery;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface GatewayTransactionRepository extends JpaRepository<GatewayTransaction, String> {

    Optional<GatewayTransaction> findByProviderAndProviderTransactionId(String provider, String providerTransactionId);

    boolean existsByProviderAndProviderTransactionId(String provider, String providerTransactionId);

    /**
     * N80 (D5) — lần thử lại thành công của một giao dịch đã hỏng (Paddle thu lại trên cùng {@code txn_}): lật dòng sổ
     * FAILED → COMPLETED. Một chiều: không có câu nào đưa COMPLETED về FAILED, nên {@code payment_failed} tới muộn không
     * làm sai sổ. Trả về số dòng đã lật (0 hoặc 1, unique {@code (provider, providerTransactionId)}).
     */
    @CrossProfileQuery("Webhook Paddle chạy không có người dùng/profile: dòng sổ được xác định bằng (provider, providerTransactionId) "
            + "— khoá unique do cổng cấp, đã có thể là dòng chưa khớp (subscriptionId/profileId NULL), giống existsBy… ngay trên.")
    @Modifying
    @Query("UPDATE GatewayTransaction t SET t.status = '" + GatewayTransaction.STATUS_COMPLETED + "', t.occurredAt = :occurredAt"
            + " WHERE t.provider = :provider AND t.providerTransactionId = :txnId AND t.status = '" + GatewayTransaction.STATUS_FAILED + "'")
    int markCompletedIfFailed(@Param("provider") String provider, @Param("txnId") String providerTransactionId,
                              @Param("occurredAt") LocalDateTime occurredAt);

    List<GatewayTransaction> findByProfileIdOrderByOccurredAtDesc(String profileId, Pageable pageable);

    @CrossProfileQuery("Màn 'chờ đối chiếu tay' của ADMIN hệ thống: giao dịch cổng đã nhận mà chưa khớp được thuê "
            + "bao nào (subscriptionId NULL) — theo định nghĩa không có profile để lọc.")
    List<GatewayTransaction> findBySubscriptionIdIsNullOrderByOccurredAtDesc(Pageable pageable);
}
