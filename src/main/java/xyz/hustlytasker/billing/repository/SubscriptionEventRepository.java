package xyz.hustlytasker.billing.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.billing.entity.SubscriptionEvent;
import xyz.hustlytasker.common.repository.CrossProfileQuery;

import java.util.List;
import java.util.Optional;

@Repository
public interface SubscriptionEventRepository extends JpaRepository<SubscriptionEvent, String> {

    List<SubscriptionEvent> findByProfileIdOrderByOccurredAtDesc(String profileId, Pageable pageable);

    /** Janitor (b): đã gửi "sắp hết thử" cho thuê bao này chưa — chống gửi lại mỗi giờ. */
    boolean existsBySubscriptionIdAndType(String subscriptionId, String type);

    /** C8 (Resume thuê bao không qua Paddle): lượt "canceled" gần nhất — {@code fromStatus} là trạng thái để trả về. */
    Optional<SubscriptionEvent> findFirstBySubscriptionIdAndTypeOrderByOccurredAtDesc(String subscriptionId, String type);

    @CrossProfileQuery("Lịch sử của MỘT thuê bao theo subscriptionId — sweep đối soát D8 đọc để so 'Paddle nói' "
            + "với 'ta nói'; subscriptionId đã hẹp hơn một profile (một profile sở hữu tối đa một gói).")
    List<SubscriptionEvent> findBySubscriptionIdOrderByOccurredAtDesc(String subscriptionId, Pageable pageable);
}
