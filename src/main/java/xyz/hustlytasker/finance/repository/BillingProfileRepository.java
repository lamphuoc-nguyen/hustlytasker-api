package xyz.hustlytasker.finance.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.finance.entity.BillingProfile;

import java.util.List;
import java.util.Optional;

@Repository
public interface BillingProfileRepository extends JpaRepository<BillingProfile, String> {

    // msg#11-13 getBillingProfiles — Profile-scoped (D9-của-F13 precedent, xem javadoc entity), không
    // implement WorkspaceScopedEntity nên WorkspaceScopedRepositoryTest bỏ qua có chủ đích, không phải sót.
    List<BillingProfile> findByProfileId(String profileId);

    // update/deleteBillingProfile (D8) — nạp có phạm vi profileId trước khi ghi/xoá.
    Optional<BillingProfile> findByIdAndProfileId(String id, String profileId);
}
