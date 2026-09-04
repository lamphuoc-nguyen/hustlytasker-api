package xyz.hustlytasker.portal.service.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.portal.service.AuditLogFilter;
import xyz.hustlytasker.portal.util.AuditDataRedactor;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P7 C2/C3/C6 — guard và clamp ở tầng service.
 *
 * <p>Mockito chứ không Testcontainers: hai thứ được kiểm ở đây (guard có được gọi không, {@code pageSize}
 * bị kẹp thành bao nhiêu) là quyết định của chính service, không phụ thuộc database. Ngữ nghĩa truy vấn đã
 * được {@code AuditLogRepositoryTwoAxisIntegrationTest} kiểm trên Postgres thật ở Giai đoạn B.
 */
@ExtendWith(MockitoExtension.class)
class AuditLogQueryServiceImplTest {

    private static final String CALLER = "user-1";
    private static final String WORKSPACE_ID = "ws-1";
    private static final String PROFILE_ID = "profile-1";

    @Mock private AuditLogRepository auditLogRepository;
    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private ProfileAccessService profileAccessService;
    @Mock private UserRepository userRepository;
    @Mock private AuditDataRedactor auditDataRedactor;

    @InjectMocks private AuditLogQueryServiceImpl service;

    // ---- C3 clamp ------------------------------------------------------------------------------------

    /**
     * msg#12 {@code clamp pageSize 1..100} — KẸP, không ném lỗi. Sáu biên trong một test vì chúng là cùng
     * một luật; tách ra sáu method chỉ làm khó thấy bảng giá trị.
     */
    @Test
    void pageSizeIsClampedAtEveryBoundaryAndNeverThrows() {
        when(auditLogRepository.searchByWorkspaceId(any(), any(), any(), any(), any(), any()))
                .thenReturn(Page.empty());

        assertEquals(25, capturedSize(null), "null ⇒ mặc định 25 (msg#22)");
        assertEquals(1, capturedSize(0), "0 ⇒ kẹp lên 1, không phải lỗi 400");
        assertEquals(1, capturedSize(-5), "âm ⇒ kẹp lên 1");
        assertEquals(1, capturedSize(1), "biên dưới đi qua nguyên vẹn");
        assertEquals(100, capturedSize(100), "biên trên đi qua nguyên vẹn");
        assertEquals(100, capturedSize(101), "101 ⇒ kẹp xuống 100");
        assertEquals(100, capturedSize(Integer.MAX_VALUE), "không có đường nào xin cả bảng");
    }

    /** Trang âm cũng kẹp, cùng lý do — không để một URL gõ tay biến thành 500. */
    @Test
    void negativePageIsClampedToZero() {
        when(auditLogRepository.searchByWorkspaceId(any(), any(), any(), any(), any(), any()))
                .thenReturn(Page.empty());

        service.searchWorkspaceAuditLogs(CALLER, WORKSPACE_ID, AuditLogFilter.NONE, -3, 25);

        assertEquals(0, capturePageable().getPageNumber());
    }

    /** Không truyền {@code Sort} — thứ tự đã ghim trong JPQL, hai nguồn thứ tự là một nguồn quá nhiều. */
    @Test
    void thePageableCarriesNoSortBecauseTheQueryOwnsTheOrdering() {
        when(auditLogRepository.searchByWorkspaceId(any(), any(), any(), any(), any(), any()))
                .thenReturn(Page.empty());

        service.searchWorkspaceAuditLogs(CALLER, WORKSPACE_ID, AuditLogFilter.NONE, 0, 25);

        assertEquals(org.springframework.data.domain.Sort.unsorted(), capturePageable().getSort());
    }

    /** {@code filter == null} phải tương đương "không lọc", không phải NPE. */
    @Test
    void aNullFilterMeansNoFilterRatherThanACrash() {
        when(auditLogRepository.searchByWorkspaceId(any(), any(), any(), any(), any(), any()))
                .thenReturn(Page.empty());

        service.searchWorkspaceAuditLogs(CALLER, WORKSPACE_ID, null, 0, 25);

        verify(auditLogRepository).searchByWorkspaceId(
                eq(WORKSPACE_ID), isNull(), isNull(), isNull(), isNull(), any());
    }

    // ---- C2 guard ------------------------------------------------------------------------------------

    /**
     * msg#4 "mỗi action tự guard". Cả SÁU method, không chỉ method danh sách — đây đúng hình dạng bug
     * §2.5 mô tả: luật đúng ở đường hay được nhìn, hở ở đường ít ai nhìn.
     */
    @Test
    void allThreeWorkspaceMethodsGuardWithWorkspaceAdmin() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(CALLER, WORKSPACE_ID, WorkspaceRole.ADMIN);

        assertThrows(AppException.class, () ->
                service.searchWorkspaceAuditLogs(CALLER, WORKSPACE_ID, AuditLogFilter.NONE, 0, 25));
        assertThrows(AppException.class, () -> service.getWorkspaceActionTypes(CALLER, WORKSPACE_ID));
        assertThrows(AppException.class, () -> service.getWorkspaceActors(CALLER, WORKSPACE_ID));

        verify(auditLogRepository, never()).searchByWorkspaceId(any(), any(), any(), any(), any(), any());
        verify(auditLogRepository, never()).findDistinctActionsByWorkspaceId(any());
        verify(auditLogRepository, never()).findDistinctActorsByWorkspaceId(any());
    }

    @Test
    void allThreeProfileMethodsGuardWithProfileAdmin() {
        doThrow(new AppException(ErrorCode.PROFILE_ACCESS_DENIED))
                .when(profileAccessService).verifyAccess(CALLER, PROFILE_ID, ProfileRole.ADMIN);

        assertThrows(AppException.class, () ->
                service.searchProfileAuditLogs(CALLER, PROFILE_ID, AuditLogFilter.NONE, 0, 25));
        assertThrows(AppException.class, () -> service.getProfileActionTypes(CALLER, PROFILE_ID));
        assertThrows(AppException.class, () -> service.getProfileActors(CALLER, PROFILE_ID));

        verify(auditLogRepository, never()).searchByProfileId(any(), any(), any(), any(), any(), any());
        verify(auditLogRepository, never()).findDistinctActionsByProfileId(any());
        verify(auditLogRepository, never()).findDistinctActorsByProfileId(any());
    }

    /** Hai trục KHÔNG được dùng chung guard — nhầm chiều là mở cửa cho nhau. */
    @Test
    void theTwoAxesDoNotBorrowEachOthersGuard() {
        when(auditLogRepository.searchByProfileId(any(), any(), any(), any(), any(), any()))
                .thenReturn(Page.empty());

        service.searchProfileAuditLogs(CALLER, PROFILE_ID, AuditLogFilter.NONE, 0, 25);

        verify(profileAccessService).verifyAccess(CALLER, PROFILE_ID, ProfileRole.ADMIN);
        verify(workspaceAccessService, never()).verifyAccess(any(), any(), any());
    }

    // ---- C5 ánh xạ -----------------------------------------------------------------------------------

    /**
     * {@code id} ra {@code String} (msg#18), và {@code beforeData}/{@code afterData} đi QUA redactor —
     * không bao giờ gán thẳng từ entity.
     */
    @Test
    void theResponseSerialisesIdAsStringAndRoutesJsonThroughTheRedactor() {
        AuditLog row = AuditLog.builder()
                .id(9007199254740993L)
                .workspaceId(WORKSPACE_ID).profileId(PROFILE_ID)
                .action("crm.client_restored").targetType("Client").targetId("1")
                .beforeData("{\"password\":\"x\"}").afterData("{\"a\":1}")
                .createdAt(LocalDateTime.now())
                .build();
        when(auditLogRepository.searchByWorkspaceId(any(), any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(row)));
        when(auditDataRedactor.redact("{\"password\":\"x\"}")).thenReturn("{\"password\":\"[REDACTED]\"}");
        when(auditDataRedactor.redact("{\"a\":1}")).thenReturn("{\"a\":1}");

        var out = service.searchWorkspaceAuditLogs(CALLER, WORKSPACE_ID, AuditLogFilter.NONE, 0, 25)
                .getContent().get(0);

        assertEquals("9007199254740993", out.id(),
                "một id vượt Number.MAX_SAFE_INTEGER phải ra dạng chuỗi, nếu không JS làm tròn nó im lặng");
        assertEquals("{\"password\":\"[REDACTED]\"}", out.beforeData());
        verify(auditDataRedactor).redact("{\"password\":\"x\"}");
        assertNull(out.actor(), "actorUserId null (cron) ⇒ actor null, nhưng DÒNG VẪN HIỆN");
    }

    /** Actor nạp theo lô: một trang nhiều dòng cùng actor ⇒ MỘT lần tra, không phải mỗi dòng một lần. */
    @Test
    void actorsAreLoadedInOneBatchNotPerRow() {
        List<AuditLog> rows = List.of(
                AuditLog.builder().id(1L).actorUserId("u1").action("a").targetType("T").build(),
                AuditLog.builder().id(2L).actorUserId("u1").action("a").targetType("T").build(),
                AuditLog.builder().id(3L).actorUserId("u2").action("a").targetType("T").build());
        when(auditLogRepository.searchByWorkspaceId(any(), any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(rows));
        when(userRepository.findAllById(any())).thenReturn(List.of());

        service.searchWorkspaceAuditLogs(CALLER, WORKSPACE_ID, AuditLogFilter.NONE, 0, 25);

        ArgumentCaptor<Iterable<String>> ids = ArgumentCaptor.captor();
        verify(userRepository).findAllById(ids.capture());
        assertEquals(2, ((java.util.Collection<String>) ids.getValue()).size(),
                "3 dòng, 2 actor riêng biệt ⇒ một lần tra với 2 id");
    }

    /** Trang toàn dòng không có actor ⇒ KHÔNG gọi database lần nào để tra người dùng. */
    @Test
    void aPageWithNoActorsSkipsTheUserLookupEntirely() {
        when(auditLogRepository.searchByWorkspaceId(any(), any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(
                        AuditLog.builder().id(1L).action("workspace.hard_deleted").targetType("Workspace").build())));

        service.searchWorkspaceAuditLogs(CALLER, WORKSPACE_ID, AuditLogFilter.NONE, 0, 25);

        verify(userRepository, never()).findAllById(any());
    }

    // ---- hạ tầng test --------------------------------------------------------------------------------

    private int capturedSize(Integer requested) {
        service.searchWorkspaceAuditLogs(CALLER, WORKSPACE_ID, AuditLogFilter.NONE, 0, requested);
        return capturePageable().getPageSize();
    }

    private Pageable capturePageable() {
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.captor();
        verify(auditLogRepository, org.mockito.Mockito.atLeastOnce()).searchByWorkspaceId(
                any(), any(), any(), any(), any(), captor.capture());
        return captor.getValue();
    }
}
