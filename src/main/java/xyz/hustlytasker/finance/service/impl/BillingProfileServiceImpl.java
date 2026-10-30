package xyz.hustlytasker.finance.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.BillingProfileRequest;
import xyz.hustlytasker.finance.dto.response.BillingProfileResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.service.BillingProfileService;
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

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

    /** Mặc định của cột {@code currency} — cùng giá trị {@code @Builder.Default} trên entity {@code BillingProfile}. */
    private static final String DEFAULT_CURRENCY = "$";

    private final WorkspaceAccessService workspaceAccessService;
    private final FinanceProfileResolver financeProfileResolver;
    private final BillingProfileRepository billingProfileRepository;
    private final AuditLogService auditLogService;
    private final EntitlementsService entitlementsService;
    private final ProfileAccessService profileAccessService;
    // Video review R2 (SPEC.md §2.1.5 / §3.2): every finance read and write needs VIEW_MONEY over the workspace (1615).
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;

    @Override
    public List<BillingProfileResponse> getBillingProfiles(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        return billingProfileRepository.findByProfileId(profileId).stream()
                .map(BillingProfileServiceImpl::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public BillingProfileResponse createBillingProfile(String callerUserId, String workspaceId,
                                                         BillingProfileRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): số tài khoản in lên MỌI hoá đơn của profile — ghi đòi Profile ADMIN, đọc giữ Workspace ADMIN.
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        entitlementsService.assertWriteAllowed(profileId); // AF A2.3 (OPEN_ITEMS N44 (3)): CRUD hồ sơ thanh toán là đường ghi

        BillingProfile profile = BillingProfile.builder()
                .profileName(request.getProfileName())
                .beneficiaryName(request.getBeneficiaryName())
                .bankName(request.getBankName())
                .accountNumber(request.getAccountNumber())
                .swiftCode(request.getSwiftCode())
                .address(request.getAddress())
                // OPEN_ITEMS N70: hai trường tuỳ chọn — mặc định chỉ ở đây (request không khai mặc định nào).
                .currency(isBlank(request.getCurrency()) ? DEFAULT_CURRENCY : request.getCurrency())
                .isDefault(Boolean.TRUE.equals(request.getIsDefault()))
                .profileId(profileId)
                .build();
        BillingProfile saved = billingProfileRepository.saveAndFlush(profile);
        demoteOtherDefaults(saved);
        recordAuditBestEffort(callerUserId, profileId, "finance.billing_profile_created", saved.getId());
        return toResponse(saved);
    }

    @Override
    @Transactional
    public BillingProfileResponse updateBillingProfile(String callerUserId, String workspaceId,
                                                         String billingProfileId, BillingProfileRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): số tài khoản in lên MỌI hoá đơn của profile — ghi đòi Profile ADMIN, đọc giữ Workspace ADMIN.
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        entitlementsService.assertWriteAllowed(profileId); // AF A2.3 (OPEN_ITEMS N44 (3)): CRUD hồ sơ thanh toán là đường ghi
        BillingProfile profile = loadScopedOrThrow(billingProfileId, profileId);

        profile.setProfileName(request.getProfileName());
        profile.setBeneficiaryName(request.getBeneficiaryName());
        profile.setBankName(request.getBankName());
        profile.setAccountNumber(request.getAccountNumber());
        profile.setSwiftCode(request.getSwiftCode());
        profile.setAddress(request.getAddress());
        // OPEN_ITEMS N70: bỏ trống hai trường tuỳ chọn ⇒ giữ giá trị đang có, không ghi đè thành mặc định.
        if (!isBlank(request.getCurrency())) {
            profile.setCurrency(request.getCurrency());
        }
        if (request.getIsDefault() != null) {
            profile.setIsDefault(request.getIsDefault());
        }
        BillingProfile saved = billingProfileRepository.saveAndFlush(profile);
        demoteOtherDefaults(saved);
        recordAuditBestEffort(callerUserId, profileId, "finance.billing_profile_updated", saved.getId());
        return toResponse(saved);
    }

    /**
     * QA S5 (BUG-S5-027) — một hồ sơ Default mỗi agency. "Make default" (và "Use by default" lúc tạo/sửa) chỉ bật cờ trên
     * hồ sơ được chọn; cờ của hồ sơ cũ chưa từng được tắt, nên DB giữ hai dòng {@code isDefault = true} và danh sách hiện
     * hai nhãn Default sau cả F5 — dữ liệu, không phải state của giao diện. Gọi SAU {@code saveAndFlush} nên hàng được giữ
     * đã nằm trong DB trước khi lệnh UPDATE theo lô (bỏ qua persistence context) chạy. Tắt cờ không bao giờ hạ hồ sơ nào.
     */
    private void demoteOtherDefaults(BillingProfile saved) {
        if (Boolean.TRUE.equals(saved.getIsDefault())) {
            billingProfileRepository.clearOtherDefaults(saved.getProfileId(), saved.getId());
        }
    }

    /**
     * OC D4 (OPEN_ITEMS N19, Q-OC-15 = b) — xoá cứng không để lại
     * vết nào ngoài dòng audit, nên audit là TRẦN (không qua {@link #recordAuditBestEffort}) và {@code record()} là
     * {@code REQUIRES_NEW} ⇒ audit ném ⇒ transaction này rollback ⇒ hàng BillingProfile còn nguyên. {@code flush()} trước
     * audit để lỗi của chính lệnh xoá nổ trước khi dòng audit kịp commit. Cùng khuôn {@code PaymentServiceImpl.deletePayment}.
     */
    @Override
    @Transactional
    public void deleteBillingProfile(String callerUserId, String workspaceId, String billingProfileId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): số tài khoản in lên MỌI hoá đơn của profile — ghi đòi Profile ADMIN, đọc giữ Workspace ADMIN.
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        entitlementsService.assertWriteAllowed(profileId); // AF A2.3 (OPEN_ITEMS N44 (3)): CRUD hồ sơ thanh toán là đường ghi
        BillingProfile profile = loadScopedOrThrow(billingProfileId, profileId);
        // Invoice.billingSnapshot đã đông cứng lúc phát hành (A6) — xoá BillingProfile không đụng hoá đơn
        // nào đã tạo, không có FK nào tham chiếu ngược từ Invoice sang bảng này.
        billingProfileRepository.delete(profile);
        billingProfileRepository.flush();
        // P7 D11 — workspaceId null (bảng Profile-scoped), profileId nói dòng audit thuộc về ai.
        auditLogService.record(null, profileId, callerUserId, "finance.billing_profile_deleted", "BillingProfile", billingProfileId);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private BillingProfile loadScopedOrThrow(String billingProfileId, String profileId) {
        return billingProfileRepository.findByIdAndProfileId(billingProfileId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_BILLING_PROFILE_NOT_FOUND));
    }

    // Giai đoạn D — workspaceId=null (bảng này Profile-scoped, không có cột đó), cùng khuôn
    // BonusConfigServiceImpl.updateBonusConfig (F13). Best-effort: một lỗi ghi audit không được kéo theo
    // rollback write chính đã commit.
    //
    // P7 F1 — helper này chỉ còn phục vụ created/updated, cả hai BỌC vì vế (a): hàng BillingProfile ở lại và tự kể.
    // deleted từng đi qua đây (bọc chỉ vì vế (b) — không có @Transactional nên ném cũng không rollback được); OC D4
    // (N19) đưa deleteBillingProfile vào @Transactional và gọi record() TRẦN — không dùng helper này nữa.
    private void recordAuditBestEffort(String callerUserId, String profileId, String action, String targetId) {
        try {
            // P7 D11 — workspaceId vẫn null (bảng Profile-scoped), nhưng profileId giờ nói được dòng
            // audit này thuộc về ai. Trước V14 nó vô hình với mọi đường đọc.
            auditLogService.record(null, profileId, callerUserId, action, "BillingProfile", targetId);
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
