package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.entity.BrandKind;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientAdminService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.service.BrandService;
import xyz.hustlytasker.media.service.ImageVariant;
import xyz.hustlytasker.media.service.MediaService;
import xyz.hustlytasker.portal.sharelink.ClientShareLinkAdminService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.LocalDateTime;

/** VX-E01. The write itself goes through {@link ClientAdminService} (client owns the table), like every client edit. */
@Service
@RequiredArgsConstructor
public class BrandServiceImpl implements BrandService {

    private static final String ACTIVE_STATUS = "ACTIVE";

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final ProfileAccessService profileAccessService;
    private final EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final ClientAdminService clientAdminService;
    private final ClientShareLinkAdminService clientShareLinkAdminService;
    private final MediaService mediaService;
    private final Clock clock;
    private final xyz.hustlytasker.tenant.access.EffectiveAccessService effectiveAccessService;

    @Override
    @Transactional
    public ClientResponse uploadLogo(String callerUserId, String workspaceId, Integer clientId, MultipartFile file) {
        Client client = load(callerUserId, workspaceId, clientId);
        String url = mediaService.storeImage(ImageVariant.CLIENT_LOGO, String.valueOf(client.getId()), file);
        clientAdminService.setLogoUrl(client.getId(), url);
        return reload(client, callerUserId, workspaceId);
    }

    @Override
    @Transactional
    public ClientResponse removeLogo(String callerUserId, String workspaceId, Integer clientId) {
        Client client = load(callerUserId, workspaceId, clientId);
        clientAdminService.setLogoUrl(client.getId(), null);
        return reload(client, callerUserId, workspaceId);
    }

    @Override
    @Transactional
    public ClientResponse setBrandKind(String callerUserId, String workspaceId, Integer clientId, BrandKind kind) {
        if (kind == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        Client brand = load(callerUserId, workspaceId, clientId);
        if (brand.getParentId() != null) {
            throw new AppException(ErrorCode.CRM_CLIENT_GROUP_ROOT_ONLY);
        }
        if (kind == BrandKind.INTERNAL && brand.getBrandKind() != BrandKind.INTERNAL && hasLiveLink(brand)) {
            throw new AppException(ErrorCode.CRM_BRAND_HAS_PORTAL_LINKS);
        }
        clientAdminService.setBrandKind(brand.getId(), kind);
        return reload(brand, callerUserId, workspaceId);
    }

    /** Any unrevoked, unexpired portal link on the brand or one of its campaigns. */
    private boolean hasLiveLink(Client brand) {
        LocalDateTime now = LocalDateTime.now(clock);
        return clientRepository.findPortalScope(brand.getId(), brand.getProfileId()).stream()
                .flatMap(c -> clientShareLinkAdminService.listClientShareLinks(c.getId(), brand.getProfileId()).stream())
                .anyMatch(l -> l.revokedAt() == null && (l.expiresAt() == null || l.expiresAt().isAfter(now)));
    }

    /** Workspace ADMIN, then profile ADMIN and the plan's write lock — the order every client-tree write uses. */
    private Client load(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        String profileId = workspace.getProfileId();
        if (profileId == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        entitlementsService.assertWriteAllowed(profileId);
        Client client = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(client.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
        return client;
    }

    private ClientResponse reload(Client client, String callerUserId, String workspaceId) {
        return ClientServiceImpl.toResponse(clientRepository.findById(client.getId()).orElse(client), null,
                effectiveAccessService.effective(callerUserId, workspaceId)
                        .covers(xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY, client.getId()));
    }
}
