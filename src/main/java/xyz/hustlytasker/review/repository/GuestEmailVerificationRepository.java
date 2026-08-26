package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.GuestEmailVerification;

@Repository
public interface GuestEmailVerificationRepository extends JpaRepository<GuestEmailVerification, String> {
}
