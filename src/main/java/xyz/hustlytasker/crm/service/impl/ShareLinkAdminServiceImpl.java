package xyz.hustlytasker.crm.service.impl;

import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.response.ClientShareLinkResponse;
import xyz.hustlytasker.crm.service.ShareLinkAdminService;
import xyz.hustlytasker.portal.sharelink.ClientShareLinkAdminService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.util.List;

/**
 * F15 Giai đoạn C — implementation duy nhất của {@link ShareLinkAdminService}. Xem javadoc interface về
 * D4/D1.
 */
@Service
@RequiredArgsConstructor
public class ShareLinkAdminServiceImpl implements ShareLinkAdminService {

    private final WorkspaceRepository workspaceRepository;
    private final ProfileAccessService profileAccessService;
    private final ClientShareLinkAdminService clientShareLinkAdminService;
    private final EntitlementsService entitlementsService;
    private final QuotaService quotaService;

    @Override
    public ClientShareLinkResponse createClientShareLink(String callerUserId, String workspaceId, Integer clientId) {
        String profileId = gateShareLinkAdmin(callerUserId, workspaceId);
        // F17 E: cổng khách là tính năng gói + trần "khách portal" (Studio 10) — đếm distinct client có link chưa thu hồi.
        entitlementsService.assertWriteAllowed(profileId);
        entitlementsService.requireFeature(profileId, "CLIENT_PORTAL");
        quotaService.assertCanAddPortalClient(profileId);
        ClientShareLinkAdminService.CreatedShareLink created =
                clientShareLinkAdminService.createClientShareLink(clientId, profileId, callerUserId);
        return toResponse(created.view(), created.rawToken());
    }

    @Override
    public void revokeClientShareLink(String callerUserId, String workspaceId, String linkId) {
        String profileId = gateShareLinkAdmin(callerUserId, workspaceId);
        clientShareLinkAdminService.revokeClientShareLink(linkId, profileId, callerUserId);
    }

    @Override
    public void setClientShareLinkPassphrase(String callerUserId, String workspaceId, String linkId,
                                             String rawPassphrase) {
        String profileId = gateShareLinkAdmin(callerUserId, workspaceId);
        // F17 E: mật khẩu link = SHARE_LINK_PROTECTION (bảng giá, mọi gói trả phí) — BG1/H7 đã build cổng, đây là gate gói.
        entitlementsService.requireFeature(profileId, "SHARE_LINK_PROTECTION");
        clientShareLinkAdminService.setClientShareLinkPassphrase(linkId, profileId, rawPassphrase, callerUserId);
    }

    @Override
    public List<ClientShareLinkResponse> listClientShareLinks(String callerUserId, String workspaceId,
                                                                Integer clientId) {
        String profileId = gateShareLinkAdmin(callerUserId, workspaceId);
        return clientShareLinkAdminService.listClientShareLinks(clientId, profileId).stream()
                .map(v -> toResponse(v, null))
                .toList();
    }

    /**
     * msg#22/#34 — D4 chốt (xem javadoc interface): "isSessionLive" không cần code riêng vì
     * {@code JwtAuthenticationFilter} đã đảm bảo điều đó cho MỌI request tới được đây. Còn lại đúng một
     * bước: {@code canManageShareLinks} = {@code ProfileAccessService.verifyAccess(ADMIN)} (checklist §0),
     * sau khi resolve {@code workspaceId -> profileId} (cùng khuôn {@code FinanceProfileResolver}).
     */
    // IDOR ordering (Giai đoạn D rule×path finding): `canManageShareLinks` cần profileId TRƯỚC KHI có thể
    // gọi ProfileAccessService — khác CrmActions (chỉ cần workspaceId, WorkspaceAccessService tự tra
    // WorkspaceMember không cần đọc Workspace trước) nên không tránh được việc đọc hàng Workspace trước
    // khi biết caller có quan hệ gì với nó. Để giảm rò rỉ tối đa trong ràng buộc đó: kiểm tra QUYỀN
    // (verifyAccess ProfileRole) TRƯỚC khi tiết lộ WORKSPACE_NOT_ACTIVE (trạng thái thùng rác — tín hiệu
    // mạnh hơn) — một người không có ProfileAccess luôn thấy PROFILE_ACCESS_DENIED bất kể workspace ACTIVE
    // hay đã xoá, đúng nguyên tắc IDOR-generic của cả dự án. Chỉ còn "workspace này chưa gán profileId nào"
    // (PAYROLL_PROFILE_UNRESOLVED) là không tránh được phải đọc trước — không có cách nào gọi verifyAccess
    // theo ProfileRole mà chưa biết profileId.
    private String gateShareLinkAdmin(String callerUserId, String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        String profileId = workspace.getProfileId();
        if (profileId == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return profileId;
    }

    private static ClientShareLinkResponse toResponse(ClientShareLinkAdminService.ShareLinkView v, String rawToken) {
        return ClientShareLinkResponse.builder()
                .id(v.id())
                .clientId(v.clientId())
                .url(rawToken == null ? null : "/share/" + rawToken)
                .createdAt(v.createdAt())
                .revokedAt(v.revokedAt())
                .expiresAt(v.expiresAt())
                .lastAccessedAt(v.lastAccessedAt())
                .accessCount(v.accessCount())
                .build();
    }
}
