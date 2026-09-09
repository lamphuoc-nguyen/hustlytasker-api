package xyz.hustlytasker.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.billing.entity.PlanCodeRedemption;

import java.util.List;

@Repository
public interface PlanCodeRedemptionRepository extends JpaRepository<PlanCodeRedemption, String> {

    boolean existsByCodeIdAndProfileId(String codeId, String profileId);

    List<PlanCodeRedemption> findByProfileIdOrderByRedeemedAtDesc(String profileId);

    long countByCodeId(String codeId);
}
