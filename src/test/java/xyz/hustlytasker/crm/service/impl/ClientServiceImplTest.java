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

    private ClientServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ClientServiceImpl(workspaceRepository, workspaceAccessService, clientRepository,
                clientAdminService, projectRepository, auditLogService);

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
    void getClients_notWorkspaceAdmin_throwsBeforeEverReadingTheWorkspaceRow() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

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
        verify(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);
        verifyNoInteractions(clientRepository);
    }

    // msg#6-8 — root clients each carry exactly one level of subsidiaries.
    @Test
    void getClients_returnsRootsWithOneLevelOfSubsidiaries() {
        Client root = client(1, "Root", null);
        Client child = client(2, "Child", 1);
        when(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(PROFILE_ID, "ACTIVE"))
                .thenReturn(List.of(root));
        when(clientRepository.findByProfileIdAndParentIdAndStatus(PROFILE_ID, 1, "ACTIVE"))
                .thenReturn(List.of(child));

        List<ClientResponse> result = service.getClients(ADMIN_ID, WORKSPACE_ID);

        assertEquals(1, result.size());
        assertEquals("Root", result.get(0).getName());
        assertEquals(1, result.get(0).getSubsidiaries().size());
        assertEquals("Child", result.get(0).getSubsidiaries().get(0).getName());
        // A sub-client's own DTO doesn't recurse further (checklist: "chỉ MỘT cấp sâu").
        assertNull(result.get(0).getSubsidiaries().get(0).getSubsidiaries());
    }

    // ---- createClient -------------------------------------------------------------------------------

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
        verify(auditLogService).record(eq(WORKSPACE_ID), eq(ADMIN_ID), eq("crm.client_soft_deleted"),
                eq("Client"), eq("1"));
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

    @Test
    void restoreClient_pastRestoreWindow_throws() {
        Client trashed = client(1, "Root", null, "SOFT_DELETED");
        trashed.setHardDeleteAfter(LocalDateTime.now().minusDays(1));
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
        inOrder.verify(clientAdminService).restoreClient(1);
        verify(auditLogService).record(WORKSPACE_ID, ADMIN_ID, "crm.client_restored", "Client", "1");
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
        verify(auditLogService).record(WORKSPACE_ID, ADMIN_ID, "crm.client_permanently_deleted", "Client", "1");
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
}
