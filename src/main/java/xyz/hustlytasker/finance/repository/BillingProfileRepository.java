package xyz.hustlytasker.finance.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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

    /**
     * QA S5 (BUG-S5-027): một hồ sơ Default mỗi agency. "Make default" chỉ bật cờ trên hồ sơ được chọn, không bao giờ tắt
     * cờ của hồ sơ cũ, nên hai hồ sơ cùng mang Default trong DB (không phải lỗi hiển thị) và "hồ sơ mặc định" thành nhập
     * nhằng. Cùng khuôn {@code PricingRuleRepository.clearOtherDefaults}.
     */
    @Modifying
    @Query("UPDATE BillingProfile p SET p.isDefault = false "
            + "WHERE p.profileId = :profileId AND p.isDefault = true AND p.id <> :keepId")
    int clearOtherDefaults(@Param("profileId") String profileId, @Param("keepId") String keepId);
}
