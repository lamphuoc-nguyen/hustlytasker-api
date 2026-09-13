package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.payroll.dto.request.UpdateBonusConfigRequest;
import xyz.hustlytasker.payroll.dto.response.BonusConfigResponse;
import xyz.hustlytasker.payroll.entity.BonusConfig;
import xyz.hustlytasker.payroll.repository.BonusConfigRepository;
import xyz.hustlytasker.payroll.service.BonusConfigService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.math.BigDecimal;

/**
 * Profile-scoped get/update, guarded by the existing {@code ProfileAccessService} (no new guard, D9).
 *
 * <p><b>Giai đoạn D finding, fixed alongside the rule×path table:</b> D3's four audited actions
 * ({@code payroll.bonus_calculated}/{@code bonus_reverted}/{@code payment_confirmed}/
 * {@code payment_reverted}) never included this write, even though changing {@code top1/2/3Percent}
 * directly changes future bonus payouts — the same "money trail" reasoning D3 used to justify
 * {@code AuditLog}'s first writer in the first place. Added a fifth action,
 * {@code payroll.bonus_config_updated}, rather than silently leaving a money-relevant write outside the
 * trail D3 just established. {@code workspaceId} is passed as {@code null} — {@code BonusConfig} is the
 * one F13 table with no {@code workspaceId} at all (D9), and {@link AuditLogService#record} already
 * documents that column as nullable for exactly this shape of action.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BonusConfigServiceImpl implements BonusConfigService {

    private final ProfileAccessService profileAccessService;
    private final BonusConfigRepository bonusConfigRepository;
    private final AuditLogService auditLogService;
    private final EntitlementsService entitlementsService;

    @Override
    public BonusConfigResponse getBonusConfig(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        // AF A2.2 (OPEN_ITEMS N44 (2)): cấu hình thưởng thuộc PAYROLL_FULL — đọc ⇒ chỉ gate tính năng.
        entitlementsService.requireFeature(profileId, "PAYROLL_FULL");
        return bonusConfigRepository.findByProfileId(profileId)
                .map(BonusConfigResponse::fromEntity)
                // D9 promoted finding: absence is the common case — default shape, not a 404.
                .orElseGet(() -> BonusConfigResponse.builder()
                        .profileId(profileId)
                        .top1Enabled(false).top1Percent(BigDecimal.ZERO)
                        .top2Enabled(false).top2Percent(BigDecimal.ZERO)
                        .top3Enabled(false).top3Percent(BigDecimal.ZERO)
                        .build());
    }

    @Override
    @Transactional
    public BonusConfigResponse updateBonusConfig(String callerUserId, String profileId,
                                                  UpdateBonusConfigRequest request) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        // AF A2.2 (OPEN_ITEMS N44 (2)(3)): sửa cấu hình thưởng là đường GHI của PAYROLL_FULL.
        entitlementsService.assertWriteAllowed(profileId);
        entitlementsService.requireFeature(profileId, "PAYROLL_FULL");

        BonusConfig config = bonusConfigRepository.findByProfileId(profileId)
                .orElseGet(() -> BonusConfig.builder().profileId(profileId).build());
        config.setTop1Enabled(request.getTop1Enabled());
        config.setTop1Percent(request.getTop1Percent());
        config.setTop2Enabled(request.getTop2Enabled());
        config.setTop2Percent(request.getTop2Percent());
        config.setTop3Enabled(request.getTop3Enabled());
        config.setTop3Percent(request.getTop3Percent());

        BonusConfig saved = bonusConfigRepository.save(config);
        // P7 D11 — workspaceId null (BonusConfig Profile-scoped); profileId là tham số của chính method này.
        // P7 F1 — best-effort: audit hỏng KHÔNG được kéo theo rollback nghiệp vụ. Khối try/catch này chỉ
        // có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy lúc flush, sau khi catch
        // đã đóng. Bỏ REQUIRES_NEW đi thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
        try {
            auditLogService.record(null, profileId, callerUserId,
            "payroll.bonus_config_updated", "BonusConfig", saved.getId());
        } catch (RuntimeException e) {
            log.warn("payroll.bonus_config.audit_write_failed", e);
        }
        return BonusConfigResponse.fromEntity(saved);
    }
}
