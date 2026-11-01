package xyz.hustlytasker.crm.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientAdminService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import org.springframework.dao.DataIntegrityViolationException;
import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.response.ClientDetailResponse;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.dto.response.ClientTrashResponse;
import xyz.hustlytasker.crm.dto.response.RestoreClientResponse;
import xyz.hustlytasker.crm.entity.Project;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F15 Giai đoạn D — pure Mockito, no Docker. Covers {@code getClients} (msg#1-8) and {@code createClient}
 * (msg#9-19, D5 advisory lock key shape + msg#16/#17's nested alt) per
 * {@code F15_CRM_SHARELINK_CHECKLIST.md} §3 cụm A. The real advisory lock and the concurrent-create race
 * can't be exercised here — see the Testcontainers race test for that.
 *
 * <p>Giai đoạn H (D3 backlog, checklist Giai đoạn F/H) adds {@code deleteClient}/{@code restoreClient}/
 * {@code permanentlyDeleteClient}/{@code getTrashedClients}/{@code getClientDetail} coverage — D8's
 * multi-level cascade, D9's lock reuse + excludeId, D10's active-children guard + DB-exception translation.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String PROFILE_ID = "profile-1";

    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private ClientRepository clientRepository;
    @Mock private ClientAdminService clientAdminService;
    @Mock private ProjectRepository projectRepository;
    @Mock private AuditLogService auditLogService;
    // Editor scope: who the caller is in the workspace, and which projects their tasks are in.
    @Mock private xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private xyz.hustlytasker.task.repository.TaskRepository taskRepository;
    @Mock private xyz.hustlytasker.tenant.access.EffectiveAccessService effectiveAccessService;
    @Mock private xyz.hustlytasker.crm.repository.WorkspaceClientMembershipRepository workspaceClients;

    /**
     * P7 F3 — mốc cố định cho cổng cửa sổ khôi phục ({@code restoreClient}).
     *
     * <p>Trước khi bean {@code Clock} được inject, cổng đó đọc {@code LocalDateTime.now()} trần, nên
     * <b>biên</b> của cửa sổ 30 ngày không kiểm được nếu không {@code Thread.sleep}. Nhánh "đã quá hạn"
     * thì vẫn có test ({@code restoreClient_pastRestoreWindow_throws}, quá 1 ngày) — thứ thiếu là chính
     * cái biên. Xem N11 / P7-10.
     */
    private static final java.time.Clock FIXED_CLOCK = java.time.Clock.fixed(
            java.time.Instant.parse("2026-09-03T10:00:00Z"), java.time.ZoneId.systemDefault());

    private static final LocalDateTime NOW = LocalDateTime.now(FIXED_CLOCK);

    private ClientServiceImpl service;

    @BeforeEach
    void setUp() {
        when(effectiveAccessService.effective(anyString(), anyString())).thenAnswer(inv ->
                new xyz.hustlytasker.tenant.access.EffectiveAccess(inv.getArgument(0), inv.getArgument(1), WorkspaceRole.MEMBER,
                        new java.util.EnumMap<>(xyz.hustlytasker.tenant.access.AccessPermission.class), java.util.Set.of()));
        service = new ClientServiceImpl(workspaceRepository, workspaceAccessService, clientRepository,
                clientAdminService,
                // V57 — brand folders; this class tests none of them, so both are plain no-op mocks.
                org.mockito.Mockito.mock(xyz.hustlytasker.client.repository.BrandFolderRepository.class),
                org.mockito.Mockito.mock(xyz.hustlytasker.client.service.BrandFolderAdminService.class),
                projectRepository, auditLogService, FIXED_CLOCK,
                // F17 E: gate gói — mock no-op (trước enforcement-start mọi gate cho qua, test này không kiểm gói)
                org.mockito.Mockito.mock(xyz.hustlytasker.billing.service.EntitlementsService.class),
                // AF B2 (N46): ghi đòi Profile ADMIN — mock no-op, luật được ghim ở ProfileLevelWriteRoleIntegrationTest
                org.mockito.Mockito.mock(xyz.hustlytasker.tenant.service.ProfileAccessService.class),
                new EditorClientScope(workspaceAccessService, workspaceMemberRepository, taskRepository, clientRepository,
                        effectiveAccessService),
                // W5 review fix: a moved client's personal-link access — pinned by ClientInviteIntegrationTest.
                org.mockito.Mockito.mock(ClientInviteAccess.class),
                mock(xyz.hustlytasker.crm.repository.ProjectWorkspaceBriefRepository.class),
                mock(ProjectEditGuard.class), effectiveAccessService, workspaceClients, taskRepository);
        when(workspaceClients.visibleClientIds(WORKSPACE_ID, PROFILE_ID)).thenReturn(java.util.Set.of(1, 2, 3, 4));
        // Default caller: a workspace admin — no editor scope applies.
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                xyz.hustlytasker.tenant.entity.WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID)
                        .role(WorkspaceRole.ADMIN).build()));

        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().id(WORKSPACE_ID).profileId(PROFILE_ID).status(WorkspaceStatus.ACTIVE).build()));
    }

    private static Client client(Integer id, String name, Integer parentId) {
        return client(id, name, parentId, "ACTIVE");
    }

    private static Client client(Integer id, String name, Integer parentId, String status) {
        return Client.builder().id(id).name(name).profileId(PROFILE_ID).parentId(parentId)
                .status(status).tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).build();
    }

    // ---- getClients --------------------------------------------------------------------------------

    // IDOR ordering — verifyAccess MUST run before any Workspace row is read, so a non-member can never
    // learn "this workspace exists and is soft-deleted" (WORKSPACE_NOT_ACTIVE) vs. "no such workspace"
    // (WORKSPACE_ACCESS_DENIED) by probing workspaceId alone. Same discipline InvoiceServiceImpl (F14) uses.
    @Test
    void getClients_notWorkspaceMember_throwsBeforeEverReadingTheWorkspaceRow() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.MEMBER);

        AppException ex = assertThrows(AppException.class, () -> service.getClients(ADMIN_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
        verifyNoInteractions(clientRepository, workspaceRepository);
    }

    @Test
    void getClients_workspaceNotActive_throwsAfterRoleIsAlreadyConfirmed() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().id(WORKSPACE_ID).profileId(PROFILE_ID).status(WorkspaceStatus.SOFT_DELETED).build()));

        AppException ex = assertThrows(AppException.class, () -> service.getClients(ADMIN_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.WORKSPACE_NOT_ACTIVE, ex.getErrorCode());
        verify(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.MEMBER);
        verifyNoInteractions(clientRepository);
    }

    // Editor scope — a MEMBER sees the projects their tasks are in, and the brands above them; nothing else.
    @Test
    void getClients_editor_seesOnlyTheProjectsTheirTasksAreInAndTheirBrands() {
        String editor = "editor-1";
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(editor, WORKSPACE_ID)).thenReturn(Optional.of(
                xyz.hustlytasker.tenant.entity.WorkspaceMember.builder().userId(editor).workspaceId(WORKSPACE_ID)
                        .role(WorkspaceRole.MEMBER).build()));
        Client brand = client(1, "Brand", null);
        Client otherBrand = client(3, "Other brand", null);
        Client mine = client(2, "My project", 1);
        Client notMine = client(4, "Not my project", 1);
        when(taskRepository.findAssignedClientIds(WORKSPACE_ID, editor)).thenReturn(List.of(2));
        when(clientRepository.findAllById(List.of(2))).thenReturn(List.of(mine));
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(brand, otherBrand));
        when(clientRepository.findByProfileIdAndParentIdIsNotNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(mine, notMine));

        List<ClientResponse> result = service.getClients(editor, WORKSPACE_ID);

        assertEquals(1, result.size());
        assertEquals("Brand", result.get(0).getName());
        assertEquals(List.of("My project"), result.get(0).getSubsidiaries().stream().map(ClientResponse::getName).toList());
    }

    // Editor scope — another project's brief answers like a missing one.
    @Test
    void getBrief_editorOutsideTheirProjects_notFound() {
        String editor = "editor-1";
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(editor, WORKSPACE_ID)).thenReturn(Optional.of(
                xyz.hustlytasker.tenant.entity.WorkspaceMember.builder().userId(editor).workspaceId(WORKSPACE_ID)
                        .role(WorkspaceRole.MEMBER).build()));
        when(taskRepository.findAssignedClientIds(WORKSPACE_ID, editor)).thenReturn(List.of());

        AppException ex = assertThrows(AppException.class, () -> service.getBrief(editor, WORKSPACE_ID, 9));
        assertEquals(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE, ex.getErrorCode());
    }

    // msg#6-8 — root clients each carry exactly one level of subsidiaries.
    @Test
    void getClients_returnsRootsWithOneLevelOfSubsidiaries() {
        Client root = client(1, "Root", null);
        Client otherRoot = client(3, "Other root", null);
        Client child = client(2, "Child", 1);
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(root, otherRoot));
        // e183dc1: every sub-client of the profile in ONE query, grouped by parent — not one query per root.
        when(clientRepository.findByProfileIdAndParentIdIsNotNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(child));

        List<ClientResponse> result = service.getClients(ADMIN_ID, WORKSPACE_ID);

        assertEquals(2, result.size());
        assertEquals("Root", result.get(0).getName());
        assertEquals(1, result.get(0).getSubsidiaries().size());
        assertEquals("Child", result.get(0).getSubsidiaries().get(0).getName());
        // A sub-client's own DTO doesn't recurse further (checklist: "chỉ MỘT cấp sâu").
        assertNull(result.get(0).getSubsidiaries().get(0).getSubsidiaries());
        // Grouping by parentId: the child lands only under its own root.
        assertEquals("Other root", result.get(1).getName());
        assertEquals(List.of(), result.get(1).getSubsidiaries());
        verify(clientRepository, never()).findByProfileIdAndParentIdAndStatus(anyString(), anyInt(), anyString());
    }

    // ---- createClient -------------------------------------------------------------------------------

    @Test
    void getClients_parentRevenueAddsOnlyChildrenCoveredByMoneyPermission() {
        var permissions = new java.util.EnumMap<xyz.hustlytasker.tenant.access.AccessPermission,
                xyz.hustlytasker.tenant.access.EffectivePermission>(xyz.hustlytasker.tenant.access.AccessPermission.class);
        permissions.put(xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY,
                new xyz.hustlytasker.tenant.access.EffectivePermission(
                        xyz.hustlytasker.tenant.access.ScopeSpec.projects(java.util.Set.of(1, 2)),
                        xyz.hustlytasker.tenant.access.PermissionSource.ROLE_DEFAULT));
        when(effectiveAccessService.effective(ADMIN_ID, WORKSPACE_ID)).thenReturn(
                new xyz.hustlytasker.tenant.access.EffectiveAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN,
                        permissions, java.util.Set.of()));
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(client(1, "Root", null)));
        when(clientRepository.findByProfileIdAndParentIdIsNotNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(client(2, "Allowed", 1), client(3, "Hidden", 1)));
        var rootRevenue = revenue(1, "100", "10");
        var childRevenue = revenue(2, "200", "20");
        var hiddenRevenue = revenue(3, "9000", "900");
        when(taskRepository.aggregateClientRevenueByWorkspaceId(eq(WORKSPACE_ID),
                eq(xyz.hustlytasker.task.util.TaskStatusCatalog.COMPLETED),
                eq(xyz.hustlytasker.task.util.TaskStatusCatalog.CANCELLED_ANY)))
                .thenReturn(List.of(rootRevenue, childRevenue, hiddenRevenue));

        var root = service.getClients(ADMIN_ID, WORKSPACE_ID).getFirst();
        assertEquals(new BigDecimal("300"), root.getRevenueUSD());
        assertEquals(new BigDecimal("30"), root.getOpenRevenueUSD());
        var allowed = root.getSubsidiaries().stream().filter(c -> c.getId() == 2).findFirst().orElseThrow();
        assertEquals(new BigDecimal("200"), allowed.getRevenueUSD());
        assertEquals(new BigDecimal("20"), allowed.getOpenRevenueUSD());
        var hidden = root.getSubsidiaries().stream().filter(c -> c.getId() == 3).findFirst().orElseThrow();
        assertNull(hidden.getRevenueUSD());
        assertNull(hidden.getOpenRevenueUSD());
    }

    private static xyz.hustlytasker.task.repository.TaskRepository.ClientRevenue revenue(int clientId, String completed, String open) {
        var revenue = mock(xyz.hustlytasker.task.repository.TaskRepository.ClientRevenue.class);
        when(revenue.getClientId()).thenReturn(clientId);
        when(revenue.getRevenueUSD()).thenReturn(new BigDecimal(completed));
        when(revenue.getOpenRevenueUSD()).thenReturn(new BigDecimal(open));
        return revenue;
    }

    @Test
    void getClients_adminDoesNotSeeUnfiledProfileProjects() {
        Client root = client(1, "Brand", null);
        Client present = client(2, "This month", 1);
        Client elsewhere = client(4, "Another month", 1);
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE")).thenReturn(List.of(root));
        when(clientRepository.findByProfileIdAndParentIdIsNotNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(present, elsewhere));
        when(workspaceClients.visibleClientIds(WORKSPACE_ID, PROFILE_ID)).thenReturn(java.util.Set.of(1, 2));
        var result = service.getClients(ADMIN_ID, WORKSPACE_ID);
        assertEquals(List.of(2), result.getFirst().getSubsidiaries().stream().map(ClientResponse::getId).toList());
    }

    @Test
    void createClient_notWorkspaceAdmin_throwsAndNeverAcquiresLock() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        AppException ex = assertThrows(AppException.class, () -> service.createClient(ADMIN_ID, WORKSPACE_ID,
                CreateClientRequest.builder().name("Acme").build()));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
        verifyNoInteractions(projectRepository, clientAdminService);
    }

    // D5 — lock acquired before any of the guard reads, keyed on (profileId, normalizedName, parentId).
    @Test
    void createClient_acquiresAdvisoryLockBeforeAnyGuardCheck() {
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of());
        when(clientAdminService.createClient("Acme", null, PROFILE_ID)).thenReturn(client(3, "Acme", null));

        service.createClient(ADMIN_ID, WORKSPACE_ID, CreateClientRequest.builder().name("Acme").build());

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        InOrderVerifier.verifyLockBeforeCreate(projectRepository, clientAdminService, keyCaptor);
        assertEquals("crm:client-name:" + PROFILE_ID + ":acme:null", keyCaptor.getValue());
    }

    // msg#16 — parent soft-deleted/merged/missing blocks creation.
    @Test
    void createClient_parentNotActive_throwsAndNeverCreates() {
        when(clientRepository.findByIdAndProfileId(9, PROFILE_ID))
                .thenReturn(Optional.of(client(9, "Parent", null, "SOFT_DELETED")));

        AppException ex = assertThrows(AppException.class, () -> service.createClient(ADMIN_ID, WORKSPACE_ID,
                CreateClientRequest.builder().name("Child").parentId(9).build()));
        assertEquals(ErrorCode.CRM_CLIENT_PARENT_NOT_ACTIVE, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    @Test
    void createClient_parentMissingEntirely_throwsSameError() {
        when(clientRepository.findByIdAndProfileId(9, PROFILE_ID)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class, () -> service.createClient(ADMIN_ID, WORKSPACE_ID,
                CreateClientRequest.builder().name("Child").parentId(9).build()));
        assertEquals(ErrorCode.CRM_CLIENT_PARENT_NOT_ACTIVE, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    // msg#17 — NFC-normalize + lowercase duplicate check, same parentId in the same profile.
    @Test
    void createClient_duplicateNameCaseInsensitive_throws() {
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(client(5, "Acme Corp", null)));

        AppException ex = assertThrows(AppException.class, () -> service.createClient(ADMIN_ID, WORKSPACE_ID,
                CreateClientRequest.builder().name("ACME CORP").build()));
        assertEquals(ErrorCode.CRM_CLIENT_DUPLICATE_NAME, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    // Sibling scoping — same name allowed under a different parent (different "cấp").
    @Test
    void createClient_sameNameUnderDifferentParent_isAllowed() {
        when(clientRepository.findByIdAndProfileId(9, PROFILE_ID))
                .thenReturn(Optional.of(client(9, "Parent", null)));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 9, "ACTIVE"))
                .thenReturn(List.of()); // only the OTHER parent's child is named "Acme Corp" (not stubbed here)
        when(clientAdminService.createClient("Acme Corp", 9, PROFILE_ID))
                .thenReturn(client(10, "Acme Corp", 9));

        ClientResponse response = service.createClient(ADMIN_ID, WORKSPACE_ID,
                CreateClientRequest.builder().name("Acme Corp").parentId(9).build());

        assertEquals("Acme Corp", response.getName());
        verify(clientAdminService).createClient("Acme Corp", 9, PROFILE_ID);
    }

    @Test
    void createClient_success_mapsResponseFromCreatedEntity() {
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of());
        when(clientAdminService.createClient("Acme", null, PROFILE_ID)).thenReturn(client(3, "Acme", null));

        ClientResponse response = service.createClient(ADMIN_ID, WORKSPACE_ID,
                CreateClientRequest.builder().name("Acme").build());

        assertEquals(3, response.getId());
        assertEquals("Acme", response.getName());
        assertEquals("ACTIVE", response.getStatus());
        assertEquals("standard", response.getTier());
        assertNull(response.getSubsidiaries(), "createClient's response is not a getClients tree node");
    }

    // ---- deleteClient (D8) ----------------------------------------------------------------------

    @Test
    void deleteClient_notWorkspaceAdmin_throwsBeforeAnyClientRead() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        AppException ex = assertThrows(AppException.class, () -> service.deleteClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
        verifyNoInteractions(clientRepository, clientAdminService, auditLogService);
    }

    @Test
    void deleteClient_clientNotFound_throws() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class, () -> service.deleteClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    // Idempotent — same shape WorkspaceServiceImpl.deleteWorkspace uses.
    @Test
    void deleteClient_alreadySoftDeleted_isIdempotentNoOp() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null, "SOFT_DELETED")));

        service.deleteClient(ADMIN_ID, WORKSPACE_ID, 1);

        verifyNoInteractions(clientAdminService, auditLogService);
    }

    // D8 — "cascade subtree" means the WHOLE descendant tree, not just one level: root -> child -> grandchild.
    @Test
    void deleteClient_cascadesToFullMultiLevelSubtree() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null)));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "ACTIVE"))
                .thenReturn(List.of(client(2, "Child", 1)));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 2, "ACTIVE"))
                .thenReturn(List.of(client(3, "Grandchild", 2)));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 3, "ACTIVE"))
                .thenReturn(List.of());

        service.deleteClient(ADMIN_ID, WORKSPACE_ID, 1);

        ArgumentCaptor<List<Integer>> idsCaptor = ArgumentCaptor.forClass(List.class);
        verify(clientAdminService).softDeleteSubtree(idsCaptor.capture(), any(), any());
        assertEquals(List.of(1, 2, 3), idsCaptor.getValue());
        verify(auditLogService).record(eq(WORKSPACE_ID), eq(PROFILE_ID), eq(ADMIN_ID), eq("crm.client_soft_deleted"),
                eq("Client"), eq("1"));
    }

    // P7 F1 — soft-delete IS recoverable (restoreClient undoes it), so the audit write is best-effort:
    // a failure here must not roll back the delete that already happened.
    @Test
    void deleteClient_auditWriteThrows_stillSoftDeletes() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null)));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "ACTIVE"))
                .thenReturn(List.of());
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        assertDoesNotThrow(() -> service.deleteClient(ADMIN_ID, WORKSPACE_ID, 1));

        verify(clientAdminService).softDeleteSubtree(eq(List.of(1)), any(), any());
    }

    // ---- restoreClient (D9) -----------------------------------------------------------------------

    @Test
    void restoreClient_notSoftDeleted_throws() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null, "ACTIVE")));

        AppException ex = assertThrows(AppException.class, () -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_NOT_SOFT_DELETED, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    /**
     * ⚠️ P6-12 (2026-09-04) — {@code hardDeleteAfter} phải neo vào {@code NOW} (đồng hồ CỐ ĐỊNH mà service
     * đọc), không vào {@code LocalDateTime.now()} thật.
     *
     * <p>Bản trước dùng {@code LocalDateTime.now().minusDays(1)}, tức test này **xanh hay đỏ tuỳ giờ trong
     * ngày**: {@code FIXED_CLOCK} là {@code 2026-09-03T10:00Z} = 17:00 giờ máy này, nên
     * {@code now().minusDays(1)} chỉ nằm TRƯỚC mốc cố định khi đồng hồ thật chưa qua 17:00. Chạy lúc 15:20
     * ⇒ xanh; chạy lúc 17:32 cùng ngày ⇒ **đỏ**, không có dòng code nào thay đổi ở giữa. Đúng như thế đã
     * xảy ra trong lượt build B2c.
     */
    @Test
    void restoreClient_pastRestoreWindow_throws() {
        Client trashed = client(1, "Root", null, "SOFT_DELETED");
        trashed.setHardDeleteAfter(NOW.minusDays(1));
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(trashed));

        AppException ex = assertThrows(AppException.class, () -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_RESTORE_WINDOW_EXPIRED, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    // D9 — reuses CRM_CLIENT_PARENT_NOT_ACTIVE, same rule createClient enforces.
    @Test
    void restoreClient_parentNotActive_throws() {
        Client trashed = client(1, "Child", 9, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(trashed));
        when(clientRepository.findByIdAndProfileId(9, PROFILE_ID))
                .thenReturn(Optional.of(client(9, "Parent", null, "SOFT_DELETED")));

        AppException ex = assertThrows(AppException.class, () -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_PARENT_NOT_ACTIVE, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    // D9 — "chặn trùng name-path" but must NOT trip over the row being restored itself (excludeId).
    @Test
    void restoreClient_collidesWithAnotherActiveSibling_throws() {
        Client trashed = client(1, "Acme", null, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(trashed));
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(client(2, "Acme", null)));

        AppException ex = assertThrows(AppException.class, () -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_DUPLICATE_NAME, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    @Test
    void restoreClient_success_acquiresLockAndRestores() {
        Client trashed = client(1, "Acme", null, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(trashed));
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of());

        service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1);

        var inOrder = inOrder(projectRepository, clientAdminService);
        inOrder.verify(projectRepository).acquireAdvisoryLock("crm:client-name:" + PROFILE_ID + ":acme:null");
        inOrder.verify(clientAdminService).restoreSubtree(List.of(1));
        verify(auditLogService).record(WORKSPACE_ID, PROFILE_ID, ADMIN_ID, "crm.client_restored", "Client", "1");
    }

    // P7 F1 — restore is itself the "undo", so its own audit write is best-effort too.
    @Test
    void restoreClient_auditWriteThrows_stillRestores() {
        Client trashed = client(1, "Acme", null, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(trashed));
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of());
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        assertDoesNotThrow(() -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));

        verify(clientAdminService).restoreSubtree(List.of(1));
    }

    /**
     * P6-9 (B0) — nửa GHI của cửa sổ 30 ngày phải đọc cùng đồng hồ với nửa ĐỌC.
     *
     * <p>Đây là test mà bản trước không thể có: khi {@code deleteClient} đóng dấu bằng
     * {@code LocalDateTime.now()} trần, {@code hardDeleteAfter} chạy theo giờ THẬT của máy chạy test nên
     * không assert được vào bất cứ giá trị nào. Với {@code clock} thì nó là một hằng số kiểm được, và
     * chính điều đó khoá luôn khả năng hồi quy: đổi lại thành {@code now()} trần ⇒ test này đỏ.
     *
     * <p>{@code deletedAt} cũng phải là cùng mốc — mọi hàng của một lượt xoá mang một dấu thời gian duy
     * nhất (hợp đồng của {@code softDeleteSubtree}).
     */
    @Test
    void deleteClient_stampsTheRestoreDeadlineFromTheInjectedClock_notWallClock() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null)));

        service.deleteClient(ADMIN_ID, WORKSPACE_ID, 1);

        verify(clientAdminService).softDeleteSubtree(List.of(1), NOW, NOW.plusDays(30));
    }

    // ---- restoreClient: subtree (P6 Giai đoạn B, Q-P6-2) --------------------------------------------

    /**
     * Trái tim của Q-P6-2. Trước lượt này, đúng cùng dữ liệu cho ra {@code restoreClient(1)} — một hàng.
     * BFS phải xuống hết cấp cháu, và thứ tự phải là BFS (gốc trước) chứ không phải thứ tự tuỳ ý, vì
     * {@code restoreSubtree} nhận {@code List} và thứ tự đó là thứ người đọc log nhìn thấy.
     */
    @Test
    void restoreClient_cascadesUpTheFullMultiLevelSubtree() {
        Client root = client(1, "Root", null, "SOFT_DELETED");
        Client child = client(2, "Child", 1, "SOFT_DELETED");
        Client grandchild = client(3, "Grandchild", 2, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(root));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "SOFT_DELETED"))
                .thenReturn(List.of(child));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 2, "SOFT_DELETED"))
                .thenReturn(List.of(grandchild));

        service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1);

        verify(clientAdminService).restoreSubtree(List.of(1, 2, 3));
    }

    /**
     * B2a — khoá advisory lấy cho MỌI cặp (tên, parentId) sắp thành ACTIVE, không chỉ của node gốc, và
     * theo thứ tự sắp xếp cố định. Bảng {@code Client} không có unique index nào trên tên, nên khoá này
     * là lớp bảo vệ DUY NHẤT — khoá thiếu một node là để hở đúng node đó.
     */
    @Test
    void restoreClient_locksEveryNameInTheSubtree_inADeterministicOrder() {
        Client root = client(1, "Zeta", null, "SOFT_DELETED");
        Client child = client(2, "Alpha", 1, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(root));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "SOFT_DELETED"))
                .thenReturn(List.of(child));

        service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1);

        // Sắp xếp theo chuỗi khoá ⇒ ":alpha:1" đứng trước ":zeta:null", bất kể thứ tự BFS.
        var inOrder = inOrder(projectRepository);
        inOrder.verify(projectRepository).acquireAdvisoryLock("crm:client-name:" + PROFILE_ID + ":alpha:1");
        inOrder.verify(projectRepository).acquireAdvisoryLock("crm:client-name:" + PROFILE_ID + ":zeta:null");
    }

    /**
     * B2 phép kiểm (1) + B2c — một node CON trùng tên với một client ACTIVE đang sống. Node gốc sạch, nên
     * bản "chỉ kiểm node gốc" sẽ để lọt ca này và tạo ra hai client ACTIVE cùng tên cùng cấp.
     *
     * <p>P6-11 chốt (2026-09-04): hậu duệ va chạm thì <b>bỏ qua và báo lại</b>, không chặn cả lượt — gốc
     * vẫn phải về được ACTIVE.
     */
    @Test
    void restoreClient_skipsADescendantThatCollidesWithALiveActiveSibling_butStillRestoresTheRest() {
        Client root = client(1, "Root", null, "SOFT_DELETED");
        Client child = client(2, "Acme", 1, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(root));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "SOFT_DELETED"))
                .thenReturn(List.of(child));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "ACTIVE"))
                .thenReturn(List.of(client(9, "Acme", 1)));

        RestoreClientResponse res = service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1);

        verify(clientAdminService).restoreSubtree(List.of(1));
        assertEquals(List.of(1), res.restoredIds());
        assertEquals(1, res.skipped().size());
        assertEquals(2, res.skipped().get(0).id());
        assertEquals(RestoreClientResponse.SkipReason.DUPLICATE_NAME_WITH_ACTIVE, res.skipped().get(0).reason());
    }

    /**
     * B2 phép kiểm (2) + B2c — hai node NGAY TRONG subtree trùng tên cùng cấp. Trạng thái này tạo được
     * thật: guard của {@code createClient} chỉ nhìn sibling ACTIVE, nên "tạo Acme → xoá → tạo Acme → xoá"
     * để lại hai hàng SOFT_DELETED cùng tên cùng parent. Phép kiểm (1) KHÔNG bắt được vì không hàng ACTIVE
     * nào tồn tại để so.
     *
     * <p><b>Luật "không chọn hộ ai thắng": CẢ HAI bị bỏ</b>, không phải giữ cái id nhỏ hơn. Đây là phần
     * dễ trôi nhất của quyết định P6-11 — chọn một là phát minh một quy tắc nghiệp vụ không ai yêu cầu.
     */
    @Test
    void restoreClient_skipsBOTHTwinsWhenTwoTrashedNodesShareANameAtTheSameLevel() {
        Client root = client(1, "Root", null, "SOFT_DELETED");
        Client firstAcme = client(2, "Acme", 1, "SOFT_DELETED");
        Client secondAcme = client(3, "acme", 1, "SOFT_DELETED"); // normalize ⇒ cùng tên
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(root));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "SOFT_DELETED"))
                .thenReturn(List.of(firstAcme, secondAcme));

        RestoreClientResponse res = service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1);

        verify(clientAdminService).restoreSubtree(List.of(1));
        assertEquals(List.of(2, 3), res.skipped().stream().map(s -> s.id()).toList(),
                "cả HAI node trùng tên phải bị bỏ — không chọn hộ ai thắng");
        assertTrue(res.skipped().stream().allMatch(
                s -> s.reason() == RestoreClientResponse.SkipReason.DUPLICATE_NAME_WITHIN_TRASH));
    }

    /**
     * B2c luật 2 — bỏ một node thì bỏ cả cây con của nó. Khôi phục một node mà cha nó ở lại thùng rác tạo
     * ra đúng trạng thái {@code CRM_CLIENT_PARENT_NOT_ACTIVE} sinh ra để ngăn.
     */
    @Test
    void restoreClient_skippingANodeAlsoSkipsItsWholeSubtree() {
        Client root = client(1, "Root", null, "SOFT_DELETED");
        Client blocked = client(2, "Acme", 1, "SOFT_DELETED");
        Client grandchild = client(3, "Innocent", 2, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(root));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "SOFT_DELETED"))
                .thenReturn(List.of(blocked));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 2, "SOFT_DELETED"))
                .thenReturn(List.of(grandchild));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "ACTIVE"))
                .thenReturn(List.of(client(9, "Acme", 1)));

        RestoreClientResponse res = service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1);

        verify(clientAdminService).restoreSubtree(List.of(1));
        assertEquals(List.of(2, 3), res.skipped().stream().map(s -> s.id()).toList());
        assertEquals(RestoreClientResponse.SkipReason.PARENT_SKIPPED, res.skipped().get(1).reason(),
                "cháu không tự va chạm gì — nó bị bỏ vì cha nó bị bỏ");
    }

    /**
     * ⚠️ Ranh giới của B2c: phép bỏ qua chỉ áp cho HẬU DUỆ. Node GỐC va chạm thì vẫn NÉM — đó là hành vi
     * đã ship từ F15 D9 cho một ca vốn đã đúng, và một {@code 200} không khôi phục được gì thì tệ hơn một
     * lỗi rõ ràng. Test {@code restoreClient_collidesWithAnotherActiveSibling_throws} ở trên ghim chiều
     * này cho gốc không có con; test này ghim nó khi gốc CÓ con (tức đường đi qua đúng vòng lặp B2c).
     */
    @Test
    void restoreClient_stillThrowsWhenTheROOTItselfCollides_evenThoughDescendantsAreSkippable() {
        Client root = client(1, "Acme", null, "SOFT_DELETED");
        Client child = client(2, "Child", 1, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(root));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "SOFT_DELETED"))
                .thenReturn(List.of(child));
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(client(9, "Acme", null)));

        AppException ex = assertThrows(AppException.class, () -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_DUPLICATE_NAME, ex.getErrorCode());
        verify(clientAdminService, never()).restoreSubtree(any());
    }

    /**
     * B3 — chỉ parent của node GỐC bị kiểm "còn ACTIVE". Parent của mọi node con nằm bên trong chính
     * subtree đang khôi phục và vẫn đang SOFT_DELETED lúc kiểm, nên kiểm chúng sẽ ném
     * CRM_CLIENT_PARENT_NOT_ACTIVE giả cho một thao tác hoàn toàn hợp lệ. Test này ghim đúng điều đó:
     * gốc có parent ACTIVE, con có parent đang trong thùng rác (chính là gốc) ⇒ vẫn phải chạy trót lọt.
     */
    @Test
    void restoreClient_doesNotDemandThatADescendantsParentIsAlreadyActive() {
        Client root = client(1, "Root", 8, "SOFT_DELETED");
        Client child = client(2, "Child", 1, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(root));
        when(clientRepository.findByIdAndProfileId(8, PROFILE_ID))
                .thenReturn(Optional.of(client(8, "LiveParent", null)));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "SOFT_DELETED"))
                .thenReturn(List.of(child));

        assertDoesNotThrow(() -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));

        verify(clientAdminService).restoreSubtree(List.of(1, 2));
    }

    /**
     * Nhánh MERGED — state diagram P6 ghi {@code MERGED} "không hiện trong UI, giữ làm rollback", và D9
     * của checklist chốt để nguyên. BFS lọc theo {@code SOFT_DELETED} nên một con MERGED không được kéo
     * lên thành ACTIVE cùng cha nó.
     */
    @Test
    void restoreClient_neverDragsAMergedChildBackToLife() {
        Client root = client(1, "Root", null, "SOFT_DELETED");
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(root));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "SOFT_DELETED"))
                .thenReturn(List.of()); // con MERGED không lọt qua bộ lọc status

        service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1);

        verify(clientAdminService).restoreSubtree(List.of(1));
        verify(clientRepository, never()).findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "MERGED");
    }

    // ---- permanentlyDeleteClient (D10, D6) ---------------------------------------------------------

    @Test
    void permanentlyDeleteClient_notSoftDeleted_throws() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null, "ACTIVE")));

        AppException ex = assertThrows(AppException.class,
                () -> service.permanentlyDeleteClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_NOT_SOFT_DELETED, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    // D6 — blocks while any non-MERGED child still exists.
    @Test
    void permanentlyDeleteClient_hasActiveChildren_throws() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null, "SOFT_DELETED")));
        when(clientRepository.existsByParentIdAndStatusNot(1, "MERGED")).thenReturn(true);

        AppException ex = assertThrows(AppException.class,
                () -> service.permanentlyDeleteClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_HAS_ACTIVE_CHILDREN, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    // D10 — the DB's own Invoice_clientId_fkey RESTRICT surfaces as DataIntegrityViolationException,
    // translated to a friendly error instead of leaking the raw constraint violation.
    @Test
    void permanentlyDeleteClient_dbRejectsBecauseOfInvoice_translatesToFriendlyError() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null, "SOFT_DELETED")));
        when(clientRepository.existsByParentIdAndStatusNot(1, "MERGED")).thenReturn(false);
        doThrow(new DataIntegrityViolationException("FK violation"))
                .when(clientAdminService).hardDeleteClient(1);

        AppException ex = assertThrows(AppException.class,
                () -> service.permanentlyDeleteClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_HAS_INVOICE, ex.getErrorCode());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void permanentlyDeleteClient_success_deletesAndAudits() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null, "SOFT_DELETED")));
        when(clientRepository.existsByParentIdAndStatusNot(1, "MERGED")).thenReturn(false);

        service.permanentlyDeleteClient(ADMIN_ID, WORKSPACE_ID, 1);

        verify(clientAdminService).hardDeleteClient(1);
        verify(auditLogService).record(WORKSPACE_ID, PROFILE_ID, ADMIN_ID, "crm.client_permanently_deleted", "Client", "1");
    }

    // P7 F1 / P7-15 — permanently_deleted is the ONE unrecoverable action among the 11: unlike the other
    // ten call sites, its audit write is intentionally NOT wrapped, so a failure here must propagate and
    // roll back the surrounding @Transactional instead of being swallowed.
    @Test
    void permanentlyDeleteClient_auditWriteThrows_propagates() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null, "SOFT_DELETED")));
        when(clientRepository.existsByParentIdAndStatusNot(1, "MERGED")).thenReturn(false);
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        assertThrows(RuntimeException.class,
                () -> service.permanentlyDeleteClient(ADMIN_ID, WORKSPACE_ID, 1));
    }

    // ---- getTrashedClients / getClientDetail (D11) -------------------------------------------------

    @Test
    void getTrashedClients_mapsFlatListWithTrashFields() {
        Client trashed = client(1, "Acme", null, "SOFT_DELETED");
        LocalDateTime deletedAt = LocalDateTime.now().minusDays(2);
        trashed.setDeletedAt(deletedAt);
        when(clientRepository.findByProfileIdAndStatusOrderByDeletedAtDesc(PROFILE_ID, "SOFT_DELETED"))
                .thenReturn(List.of(trashed));

        List<ClientTrashResponse> result = service.getTrashedClients(ADMIN_ID, WORKSPACE_ID);

        assertEquals(1, result.size());
        assertEquals("Acme", result.get(0).getName());
        assertEquals(deletedAt, result.get(0).getDeletedAt());
    }

    @Test
    void getClientDetail_notFound_throws() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> service.getClientDetail(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE, ex.getErrorCode());
    }

    @Test
    void getClientDetail_includesSubsidiariesAndProjects() {
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID))
                .thenReturn(Optional.of(client(1, "Root", null)));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "ACTIVE"))
                .thenReturn(List.of(client(2, "Child", 1)));
        Project project = Project.builder().id(7).name("Website").code("WEB").clientId(1)
                .createdAt(LocalDateTime.now()).build();
        when(projectRepository.findByClientId(1)).thenReturn(List.of(project));

        ClientDetailResponse detail = service.getClientDetail(ADMIN_ID, WORKSPACE_ID, 1);

        assertEquals("Root", detail.getName());
        assertEquals(1, detail.getSubsidiaries().size());
        assertEquals(1, detail.getProjects().size());
        assertEquals("Website", detail.getProjects().get(0).getName());
    }

    /** Tiny helper isolating the InOrder verification noise from the test bodies above. */
    private static final class InOrderVerifier {
        static void verifyLockBeforeCreate(ProjectRepository projectRepository, ClientAdminService clientAdminService,
                                            ArgumentCaptor<String> keyCaptor) {
            var inOrder = inOrder(projectRepository, clientAdminService);
            inOrder.verify(projectRepository).acquireAdvisoryLock(keyCaptor.capture());
            inOrder.verify(clientAdminService).createClient(anyString(), any(), anyString());
        }
    }

    // ---- P7 F3 / N11 — BIÊN của cửa sổ khôi phục ----------------------------------------------------

    /**
     * {@code hardDeleteAfter} ĐÚNG BẰNG "bây giờ" ⇒ <b>vẫn khôi phục được</b>.
     *
     * <p>Đây là mốc đáng giá nhất trong ba mốc: cổng viết là {@code hardDeleteAfter.isBefore(now)}, nên
     * bằng nhau KHÔNG phải "đã hết hạn". Đó là một quyết định thật về hành vi — biên đóng hay mở — và
     * trước lượt này không dòng nào ghim nó: đổi thành {@code !isAfter(now)} sẽ siết cửa sổ đi một
     * khoảnh khắc mà không làm đỏ test nào.
     */
    @Test
    void restoreIsStillAllowedWhenTheDeadlineEqualsNow() {
        arrangeTrashedRoot(NOW);

        assertDoesNotThrow(() -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        verify(clientAdminService).restoreSubtree(List.of(1));
    }

    /** Một giây TRƯỚC biên ⇒ còn khôi phục được. */
    @Test
    void restoreIsAllowedOneSecondBeforeTheDeadline() {
        arrangeTrashedRoot(NOW.plusSeconds(1));

        assertDoesNotThrow(() -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        verify(clientAdminService).restoreSubtree(List.of(1));
    }

    /**
     * Một giây SAU biên ⇒ hết hạn.
     *
     * <p>{@code restoreClient_pastRestoreWindow_throws} đã kiểm nhánh này ở mốc "quá 1 ngày" — mốc đó
     * xanh kể cả khi cổng bị lệch hàng giờ. Một giây là mốc duy nhất phân biệt được cổng đúng với cổng
     * gần đúng.
     */
    @Test
    void restoreIsRejectedOneSecondAfterTheDeadline() {
        arrangeTrashedRoot(NOW.minusSeconds(1));

        AppException ex = assertThrows(AppException.class,
                () -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        assertEquals(ErrorCode.CRM_CLIENT_RESTORE_WINDOW_EXPIRED, ex.getErrorCode());
        verifyNoInteractions(clientAdminService);
    }

    /** {@code hardDeleteAfter == null} ⇒ không có cửa sổ nào để hết hạn. */
    @Test
    void restoreIsAllowedWhenThereIsNoDeadlineAtAll() {
        arrangeTrashedRoot(null);

        assertDoesNotThrow(() -> service.restoreClient(ADMIN_ID, WORKSPACE_ID, 1));
        verify(clientAdminService).restoreSubtree(List.of(1));
    }

    /** Client gốc trong thùng rác, không cha, không trùng tên — chỉ còn cổng thời gian quyết định. */
    private void arrangeTrashedRoot(LocalDateTime hardDeleteAfter) {
        Client trashed = client(1, "Root", null, "SOFT_DELETED");
        trashed.setHardDeleteAfter(hardDeleteAfter);
        when(clientRepository.findByIdAndProfileId(1, PROFILE_ID)).thenReturn(Optional.of(trashed));
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of());
    }
}
