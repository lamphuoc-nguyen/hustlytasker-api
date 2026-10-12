package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.UpdateBonusConfigRequest;
import xyz.hustlytasker.payroll.dto.response.BonusConfigResponse;
import xyz.hustlytasker.payroll.entity.BonusTier;
import xyz.hustlytasker.payroll.repository.BonusTierRepository;
import xyz.hustlytasker.payroll.service.BonusConfigService;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.4, §4.5, §10.4) — bonus tiers of an agency profile, through
 * {@link BonusTierRepository}. Profile-scoped (D9): guarded by {@code ProfileAccessService} (ADMIN); reads gate the feature
 * only (GRACE still reads, D6), writes also the plan's write lock.
 *
 * <p><b>Rules (1596 {@code BONUS_TIER_INVALID}, one code, the broken rule in the message):</b> {@code tiers} present (an empty
 * list = no bonus), at most {@link BonusTier#MAX_TIERS}, each {@code rank} 1..10 and used once, {@code enabled} set,
 * {@code percent} 0..100. Gaps are allowed (tiers 1 and 3 only: the editor ranked 2nd gets nothing).
 *
 * <p><b>Replace-all</b> in one transaction: bulk delete of the profile's tiers (runs at once) then the new rows — a derived
 * delete would flush after the inserts and trip the (profileId, rank) unique.
 *
 * <p>Audit {@code payroll.bonus_config_updated} (target {@code BonusTier}, id = the profile) with the tiers before and after —
 * best-effort: the rows themselves are the trace of the new state (P7 F1). {@code workspaceId} null: profile-scoped.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BonusConfigServiceImpl implements BonusConfigService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final ProfileAccessService profileAccessService;
    private final BonusTierRepository bonusTierRepository;
    private final AuditLogService auditLogService;
    private final EntitlementsService entitlementsService;

    @Override
    @Transactional(readOnly = true)
    public BonusConfigResponse getBonusConfig(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        // AF A2.2 (N44 (2)): bonus settings belong to PAYROLL_FULL — a read gates the feature only.
        entitlementsService.requireFeature(profileId, PayrollAccessGuard.FEATURE);
        return BonusConfigResponse.of(profileId, bonusTierRepository.findByProfileIdOrderByRankAsc(profileId));
    }

    @Override
    @Transactional
    public BonusConfigResponse updateBonusConfig(String callerUserId, String profileId, UpdateBonusConfigRequest request) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        // AF A2.2 (N44 (2)(3)): changing the bonus settings is a PAYROLL_FULL write.
        entitlementsService.assertWriteAllowed(profileId);
        entitlementsService.requireFeature(profileId, PayrollAccessGuard.FEATURE);
        List<UpdateBonusConfigRequest.Tier> tiers = validate(request);

        List<Map<String, Object>> beforeData = describe(bonusTierRepository.findByProfileIdOrderByRankAsc(profileId));

        bonusTierRepository.deleteByProfileId(profileId);
        List<BonusTier> fresh = new ArrayList<>();
        for (UpdateBonusConfigRequest.Tier tier : tiers) {
            fresh.add(BonusTier.builder()
                    .profileId(profileId)
                    .rank(tier.getRank())
                    .enabled(tier.getEnabled())
                    .percent(tier.getPercent())
                    .build());
        }
        List<BonusTier> saved = new ArrayList<>(bonusTierRepository.saveAll(fresh));
        saved.sort(Comparator.comparing(BonusTier::getRank));

        try {
            auditLogService.record(null, profileId, callerUserId, "payroll.bonus_config_updated", "BonusTier", profileId,
                    Map.of("tiers", beforeData), Map.of("tiers", describe(saved)));
        } catch (RuntimeException e) {
            log.warn("payroll.bonus_config.audit_write_failed", e);
        }
        return BonusConfigResponse.of(profileId, saved);
    }

    /** The request's tiers in rank order, or 1596 naming the first broken rule. */
    static List<UpdateBonusConfigRequest.Tier> validate(UpdateBonusConfigRequest request) {
        if (request == null || request.getTiers() == null) {
            throw invalid("thiếu danh sách tiers");
        }
        List<UpdateBonusConfigRequest.Tier> tiers = request.getTiers();
        if (tiers.size() > BonusTier.MAX_TIERS) {
            throw invalid("tối đa " + BonusTier.MAX_TIERS + " bậc");
        }
        Set<Integer> ranks = new HashSet<>();
        for (UpdateBonusConfigRequest.Tier tier : tiers) {
            if (tier == null || tier.getRank() == null) {
                throw invalid("mỗi bậc cần rank");
            }
            int rank = tier.getRank();
            if (rank < 1 || rank > BonusTier.MAX_TIERS) {
                throw invalid("rank " + rank + " ngoài khoảng 1-" + BonusTier.MAX_TIERS);
            }
            if (!ranks.add(rank)) {
                throw invalid("rank " + rank + " bị lặp");
            }
            if (tier.getEnabled() == null) {
                throw invalid("bậc " + rank + " thiếu enabled");
            }
            BigDecimal percent = tier.getPercent();
            if (percent == null || percent.signum() < 0 || percent.compareTo(HUNDRED) > 0) {
                throw invalid("phần trăm của bậc " + rank + " phải từ 0 đến 100");
            }
        }
        List<UpdateBonusConfigRequest.Tier> ordered = new ArrayList<>(tiers);
        ordered.sort(Comparator.comparing(UpdateBonusConfigRequest.Tier::getRank));
        return ordered;
    }

    private static AppException invalid(String detail) {
        return new AppException(ErrorCode.BONUS_TIER_INVALID, detail);
    }

    private static List<Map<String, Object>> describe(List<BonusTier> tiers) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (BonusTier tier : tiers) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", tier.getRank());
            row.put("enabled", tier.getEnabled());
            row.put("percent", tier.getPercent() != null ? tier.getPercent().stripTrailingZeros().toPlainString() : null);
            out.add(row);
        }
        return out;
    }
}
