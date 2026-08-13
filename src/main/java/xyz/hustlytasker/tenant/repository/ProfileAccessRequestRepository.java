package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.AccessRequestStatus;
import xyz.hustlytasker.tenant.entity.ProfileAccessRequest;

import java.util.List;
import java.util.Optional;

@Repository
public interface ProfileAccessRequestRepository extends JpaRepository<ProfileAccessRequest, String> {

    // Unique DB constraint is (userId, targetProfileId) with no status column (V1 baseline) — at
    // most one row can ever exist per pair, so callers must upsert this row rather than insert a
    // fresh one when re-requesting after a REJECTED outcome.
    Optional<ProfileAccessRequest> findByUserIdAndTargetProfileId(String userId, String targetProfileId);

    long countByUserIdAndStatus(String userId, AccessRequestStatus status);

    // E5: roster PENDING request nhắm vào 1 Profile cụ thể (không phải request do 1 user gửi đi).
    List<ProfileAccessRequest> findByTargetProfileIdAndStatus(String targetProfileId, AccessRequestStatus status);
}
