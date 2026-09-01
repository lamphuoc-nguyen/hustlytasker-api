package xyz.hustlytasker.finance.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.BillingProfileRequest;
import xyz.hustlytasker.finance.dto.response.BillingProfileResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.service.BillingProfileService;
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.List;

/**
 * F14 Giai đoạn C, D8 — {@code BillingProfile} là Profile-scoped (§0, cùng hình dạng {@code BonusConfig}
 * của F13 D9), nên mọi guard ở đây resolve {@code workspaceId -> profileId} qua
 * {@link FinanceProfileResolver} trước khi chạm repository, chứ không lọc theo {@code workspaceId} trực
 * tiếp (cột đó không tồn tại trên bảng này).
 *
 * <p>Giai đoạn D — bảng rule × path tự phát hiện ra CRUD của bảng này chưa từng ghi audit, dù nó là dữ
 * liệu ảnh hưởng trực tiếp tới khối PAYMENT INFORMATION in trên mọi hoá đơn tương lai — cùng lý do và
 * cùng cách xử lý {@code BonusConfigServiceImpl} (F13) đã dùng cho {@code updateBonusConfig}:
 * {@code workspaceId = null} (bảng này không có cột đó, Profile-scoped), best-effort (try/catch, không
 * chặn write chính nếu audit hỏng).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillingProfileServiceImpl implements BillingProfileService {

    private final WorkspaceAccessService workspaceAccessService;
    private final FinanceProfileResolver financeProfileResolver;
    private final BillingProfileRepository billingProfileRepository;
    private final AuditLogService auditLogService;

    @Override
    public List<BillingProfileResponse> getBillingProfiles(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        return billingProfileRepository.findByProfileId(profileId).stream()
                .map(BillingProfileServiceImpl::toResponse)
                .toList();
    }

    @Override
    public BillingProfileResponse createBillingProfile(String callerUserId, String workspaceId,
                                                         BillingProfileRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);

        BillingProfile profile = BillingProfile.builder()
                .profileName(request.getProfileName())
                .beneficiaryName(request.getBeneficiaryName())
                .bankName(request.getBankName())
                .accountNumber(request.getAccountNumber())
                .swiftCode(request.getSwiftCode())
                .address(request.getAddress())
                .currency(request.getCurrency())
                .isDefault(request.getIsDefault())
                .profileId(profileId)
                .build();
        BillingProfile saved = billingProfileRepository.save(profile);
        recordAuditBestEffort(callerUserId, "finance.billing_profile_created", saved.getId());
        return toResponse(saved);
    }

    @Override
    public BillingProfileResponse updateBillingProfile(String callerUserId, String workspaceId,
                                                         String billingProfileId, BillingProfileRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        BillingProfile profile = loadScopedOrThrow(billingProfileId, profileId);

        profile.setProfileName(request.getProfileName());
        profile.setBeneficiaryName(request.getBeneficiaryName());
        profile.setBankName(request.getBankName());
        profile.setAccountNumber(request.getAccountNumber());
        profile.setSwiftCode(request.getSwiftCode());
        profile.setAddress(request.getAddress());
        profile.setCurrency(request.getCurrency());
        profile.setIsDefault(request.getIsDefault());
        BillingProfile saved = billingProfileRepository.save(profile);
        recordAuditBestEffort(callerUserId, "finance.billing_profile_updated", saved.getId());
        return toResponse(saved);
    }

    @Override
    public void deleteBillingProfile(String callerUserId, String workspaceId, String billingProfileId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        BillingProfile profile = loadScopedOrThrow(billingProfileId, profileId);
        // Invoice.billingSnapshot đã đông cứng lúc phát hành (A6) — xoá BillingProfile không đụng hoá đơn
        // nào đã tạo, không có FK nào tham chiếu ngược từ Invoice sang bảng này.
        billingProfileRepository.delete(profile);
        recordAuditBestEffort(callerUserId, "finance.billing_profile_deleted", billingProfileId);
    }

    private BillingProfile loadScopedOrThrow(String billingProfileId, String profileId) {
        return billingProfileRepository.findByIdAndProfileId(billingProfileId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_BILLING_PROFILE_NOT_FOUND));
    }

    // Giai đoạn D — workspaceId=null (bảng này Profile-scoped, không có cột đó), cùng khuôn
    // BonusConfigServiceImpl.updateBonusConfig (F13). Best-effort: một lỗi ghi audit không được kéo theo
    // rollback write chính đã commit.
    private void recordAuditBestEffort(String callerUserId, String action, String targetId) {
        try {
            auditLogService.record(null, callerUserId, action, "BillingProfile", targetId);
        } catch (RuntimeException e) {
            log.warn("finance.billing_profile.audit_write_failed action={} targetId={}", action, targetId, e);
        }
    }

    private static BillingProfileResponse toResponse(BillingProfile p) {
        return BillingProfileResponse.builder()
                .id(p.getId())
                .profileName(p.getProfileName())
                .beneficiaryName(p.getBeneficiaryName())
                .bankName(p.getBankName())
                .accountNumber(p.getAccountNumber())
                .swiftCode(p.getSwiftCode())
                .address(p.getAddress())
                .currency(p.getCurrency())
                .isDefault(p.getIsDefault())
                .build();
    }
}
