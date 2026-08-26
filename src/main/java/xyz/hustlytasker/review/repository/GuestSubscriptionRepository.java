package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.GuestSubscription;

@Repository
public interface GuestSubscriptionRepository extends JpaRepository<GuestSubscription, String> {
}
