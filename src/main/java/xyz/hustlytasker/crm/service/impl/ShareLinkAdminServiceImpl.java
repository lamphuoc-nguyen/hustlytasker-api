package xyz.hustlytasker.crm.service.impl;

import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import lombok.RequiredArgsConstructor;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.crm.dto.request.ShareLinkAccessRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
    private final ClientRepository clientRepository;
    private final AgencyBrandService agencyBrandService;
    private final EmailService emailService;
    private final java.time.Clock clock;

    /** Where the portal lives — the same setting review links are built from. */
    @org.springframework.beans.factory.annotation.Value("${app.review.client-portal-base-url:http://localhost:3000}")
    private String portalBaseUrl;

    /**
     * N82: một transaction cho cả kiểm trần lẫn tạo link — khoá trần khách portal giữ tới lúc link mới commit, nên lượt song
     * song cho khách thứ hai đếm sau lượt này.
     */
    @Override
    @Transactional
    public ClientShareLinkResponse createClientShareLink(String callerUserId, String workspaceId, Integer clientId,
                                                         ShareLinkAccessRequest request) {
        String profileId = gateShareLinkAdmin(callerUserId, workspaceId);
        // F17 E: cổng khách là tính năng gói + trần "khách portal" (Studio 10) — đếm distinct client có link chưa thu hồi.
        entitlementsService.assertWriteAllowed(profileId);
        entitlementsService.requireFeature(profileId, "CLIENT_PORTAL");
        // VX-E01: an internal brand (or a campaign under one) never gets a portal link.
        clientRepository.findByIdAndProfileId(clientId, profileId).ifPresent(c -> {
            Client brand = c.getParentId() == null ? c : clientRepository.findById(c.getParentId()).orElse(c);
            if (brand.getBrandKind() == xyz.hustlytasker.client.entity.BrandKind.INTERNAL) {
                throw new AppException(ErrorCode.CRM_INTERNAL_BRAND_NO_PORTAL);
            }
        });
        quotaService.assertCanAddPortalClient(profileId);
        String guestEmail = request == null || request.guestEmail() == null || request.guestEmail().isBlank()
                ? null : request.guestEmail().trim().toLowerCase(java.util.Locale.ROOT);
        ClientShareLinkAdminService.CreatedShareLink created = clientShareLinkAdminService.createClientShareLink(
                clientId, profileId, callerUserId, access(request, guestEmail));
        if (guestEmail != null) {
            // Async and best-effort (EmailService): the response still carries the link once, so it can be sent by hand.
            String projectName = clientRepository.findById(clientId).map(Client::getName).orElse("a project");
            emailService.sendProjectGuestInvitationEmail(guestEmail, projectName, request.role().label(),
                    portalBaseUrl + "/share/" + created.rawToken(), created.view().expiresAt(),
                    agencyBrandService.forProfile(profileId).toMailBrand());
        }
        return toResponse(created.view(), created.rawToken());
    }

    @Override
    public ClientShareLinkResponse updateClientShareLinkAccess(String callerUserId, String workspaceId, String linkId,
                                                               ShareLinkAccessRequest request) {
        String profileId = gateShareLinkAdmin(callerUserId, workspaceId);
        entitlementsService.assertWriteAllowed(profileId);
        return toResponse(clientShareLinkAdminService.updateClientShareLinkAccess(
                linkId, profileId, access(request, null), Boolean.TRUE.equals(request.keepExpiry()), callerUserId), null);
    }

    /** The role's two flags, and the expiry counted from now. No request = every link before VX-D28. */
    private ClientShareLinkAdminService.LinkAccess access(ShareLinkAccessRequest request, String guestEmail) {
        if (request == null) {
            return ClientShareLinkAdminService.LinkAccess.FULL;
        }
        java.time.LocalDateTime expiresAt = request.expiresInDays() == null ? null
                : java.time.LocalDateTime.now(clock).plusDays(request.expiresInDays());
        return new ClientShareLinkAdminService.LinkAccess(
                request.role().canComment(), request.role().canApprove(), expiresAt, guestEmail);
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
                .role(ShareLinkAccessRequest.PortalLinkRole.of(v.canComment(), v.canApprove()).name())
                .guestEmail(v.guestEmail())
                .hasPassword(v.hasPassword())
                .build();
    }
}
