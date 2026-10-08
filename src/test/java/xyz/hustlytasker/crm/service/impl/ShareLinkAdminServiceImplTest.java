package xyz.hustlytasker.crm.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.response.ClientShareLinkResponse;
import xyz.hustlytasker.portal.sharelink.ClientShareLinkAdminService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F15 Giai đoạn D — pure Mockito. Covers {@code gateShareLinkAdmin} (msg#22/#34, shared by all three
 * methods per checklist §3's "gateShareLinkAdmin is the one private helper both ShareLinkActions methods
 * share" note) and the D4 resolution: no isSessionLive check of its own, only
 * {@code canManageShareLinks = ProfileAccessService.verifyAccess(ADMIN)}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ShareLinkAdminServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String PROFILE_ID = "profile-1";

    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private ProfileAccessService profileAccessService;
    @Mock private ClientShareLinkAdminService clientShareLinkAdminService;
    @Mock private xyz.hustlytasker.billing.service.AgencyBrandService agencyBrandService;
    @Mock private xyz.hustlytasker.auth.service.EmailService emailService;

    private ShareLinkAdminServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ShareLinkAdminServiceImpl(workspaceRepository, profileAccessService,
                clientShareLinkAdminService,
                // F17 E: gate gói/quota — mock no-op
                org.mockito.Mockito.mock(xyz.hustlytasker.billing.service.EntitlementsService.class), org.mockito.Mockito.mock(xyz.hustlytasker.billing.service.QuotaService.class),
                // VX-D28: guest invitation email — project/agency names and the mail sender, unused on these paths.
                org.mockito.Mockito.mock(xyz.hustlytasker.client.repository.ClientRepository.class),
                agencyBrandService,
                emailService,
                java.time.Clock.systemUTC());
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().id(WORKSPACE_ID).profileId(PROFILE_ID).status(WorkspaceStatus.ACTIVE).build()));
    }

    @Test
    void createClientShareLink_workspaceNotActive_throwsBeforeGatingOrCallingPort() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().id(WORKSPACE_ID).profileId(PROFILE_ID).status(WorkspaceStatus.SOFT_DELETED).build()));

        AppException ex = assertThrows(AppException.class,
                () -> service.createClientShareLink(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.WORKSPACE_NOT_ACTIVE, ex.getErrorCode());
        // IDOR ordering (rule×path finding, Giai đoạn D): ProfileRole phải được xác nhận TRƯỚC khi
        // WORKSPACE_NOT_ACTIVE (tín hiệu "workspace tồn tại và đã vào thùng rác") bị tiết lộ — nên
        // profileAccessService VẪN được gọi (và ở đây được stub mặc định là pass) trước khi ném lỗi này.
        verify(profileAccessService).verifyAccess(ADMIN_ID, PROFILE_ID, ProfileRole.ADMIN);
        verifyNoInteractions(clientShareLinkAdminService);
    }

    @Test
    void createClientShareLink_workspaceWithoutProfile_throwsProfileUnresolved() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().id(WORKSPACE_ID).profileId(null).status(WorkspaceStatus.ACTIVE).build()));

        AppException ex = assertThrows(AppException.class,
                () -> service.createClientShareLink(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.PAYROLL_PROFILE_UNRESOLVED, ex.getErrorCode());
        verifyNoInteractions(profileAccessService, clientShareLinkAdminService);
    }

    // msg#25 — not OWNER/ADMIN of the profile.
    @Test
    void createClientShareLink_notProfileAdmin_throwsAndNeverCallsThePort() {
        doThrow(new AppException(ErrorCode.PROFILE_ACCESS_DENIED))
                .when(profileAccessService).verifyAccess(ADMIN_ID, PROFILE_ID, ProfileRole.ADMIN);

        AppException ex = assertThrows(AppException.class,
                () -> service.createClientShareLink(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.PROFILE_ACCESS_DENIED, ex.getErrorCode());
        verifyNoInteractions(clientShareLinkAdminService);
    }

    // IDOR fix (rule×path finding, Giai đoạn D): a non-admin caller must see the SAME PROFILE_ACCESS_DENIED
    // whether the target workspace is ACTIVE or already soft-deleted — the ACTIVE-ness of a workspace the
    // caller has no proven relationship to must never leak ahead of the role check.
    @Test
    void createClientShareLink_notProfileAdmin_seesTheSameErrorRegardlessOfWorkspaceActiveState() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().id(WORKSPACE_ID).profileId(PROFILE_ID).status(WorkspaceStatus.SOFT_DELETED).build()));
        doThrow(new AppException(ErrorCode.PROFILE_ACCESS_DENIED))
                .when(profileAccessService).verifyAccess(ADMIN_ID, PROFILE_ID, ProfileRole.ADMIN);

        AppException ex = assertThrows(AppException.class,
                () -> service.createClientShareLink(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.PROFILE_ACCESS_DENIED, ex.getErrorCode(),
                "must never leak WORKSPACE_NOT_ACTIVE ahead of a failed role check");
        verifyNoInteractions(clientShareLinkAdminService);
    }

    // D4 — no separate isSessionLive call exists; gating a live caller is exactly one call.
    @Test
    void createClientShareLink_gate_isExactlyOneProfileAccessCheckNoMore() {
        when(clientShareLinkAdminService.createClientShareLink(1, PROFILE_ID, ADMIN_ID,
                ClientShareLinkAdminService.LinkAccess.FULL))
                .thenReturn(new ClientShareLinkAdminService.CreatedShareLink("raw-token",
                        view("link-1", 1)));

        service.createClientShareLink(ADMIN_ID, WORKSPACE_ID, 1);

        verify(profileAccessService, times(1)).verifyAccess(ADMIN_ID, PROFILE_ID, ProfileRole.ADMIN);
        verifyNoMoreInteractions(profileAccessService);
    }

    @Test
    void createClientShareLink_success_urlCarriesRawTokenOnlyOnce() {
        when(clientShareLinkAdminService.createClientShareLink(1, PROFILE_ID, ADMIN_ID,
                ClientShareLinkAdminService.LinkAccess.FULL))
                .thenReturn(new ClientShareLinkAdminService.CreatedShareLink("raw-token", view("link-1", 1)));

        ClientShareLinkResponse response = service.createClientShareLink(ADMIN_ID, WORKSPACE_ID, 1);

        assertEquals("/share/raw-token", response.getUrl());
        assertEquals("link-1", response.getId());
    }

    @Test
    void revokeClientShareLink_gatesThenDelegates() {
        service.revokeClientShareLink(ADMIN_ID, WORKSPACE_ID, "link-1");

        verify(profileAccessService).verifyAccess(ADMIN_ID, PROFILE_ID, ProfileRole.ADMIN);
        verify(clientShareLinkAdminService).revokeClientShareLink("link-1", PROFILE_ID, ADMIN_ID);
    }

    @Test
    void listClientShareLinks_neverExposesUrl() {
        when(clientShareLinkAdminService.listClientShareLinks(1, PROFILE_ID))
                .thenReturn(List.of(view("link-1", 1)));

        List<ClientShareLinkResponse> responses = service.listClientShareLinks(ADMIN_ID, WORKSPACE_ID, 1);

        assertEquals(1, responses.size());
        assertNull(responses.get(0).getUrl(), "listClientShareLinks must never carry a raw token url");
    }

    private static ClientShareLinkAdminService.ShareLinkView view(String id, Integer clientId) {
        return new ClientShareLinkAdminService.ShareLinkView(id, clientId, PROFILE_ID, "admin-1",
                LocalDateTime.now(), null, null, null, 0, true, true, null, false);
    }

    /** OC F1 (BG6): lời mời guest đi với thương hiệu của profile sở hữu workspace — đúng giá trị AgencyBrandService trả. */
    @Test
    void createClientShareLink_guestInvitationCarriesTheWorkspaceAgencysBrand() {
        xyz.hustlytasker.billing.service.AgencyBrand brand =
                new xyz.hustlytasker.billing.service.AgencyBrand("Blue Fox Studio", null, null, true, true);
        when(agencyBrandService.forProfile(PROFILE_ID)).thenReturn(brand);
        when(clientShareLinkAdminService.createClientShareLink(eq(1), eq(PROFILE_ID), eq(ADMIN_ID), any()))
                .thenReturn(new ClientShareLinkAdminService.CreatedShareLink("raw-token", view("link-1", 1)));

        service.createClientShareLink(ADMIN_ID, WORKSPACE_ID, 1, new xyz.hustlytasker.crm.dto.request.ShareLinkAccessRequest(
                xyz.hustlytasker.crm.dto.request.ShareLinkAccessRequest.PortalLinkRole.VIEWER, null, "guest@example.com", null));

        verify(emailService).sendProjectGuestInvitationEmail(eq("guest@example.com"), anyString(), anyString(),
                anyString(), any(), eq(brand.toMailBrand()));
    }
}
