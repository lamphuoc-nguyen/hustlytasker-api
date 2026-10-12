package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.CreatePayrollAdjustmentRequest;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodItemResponse;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A — pure Mockito, {@link PayrollAdjustmentServiceImpl}: adjustments only into an OPEN period (1604),
 * never zero (1200), one per source item (H4: the same one again is a retry, another one is 1594), a removed editor is made
 * up to against their own source item (H2), delete only while OPEN with a bare audit.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollAdjustmentServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String PERIOD_ID = "november";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_ID = "editor-1";

    @Mock private PayrollAccessGuard accessGuard;
    @Mock private PayrollPeriodItemRepository itemRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private AuditLogService auditLogService;

    private PayrollAdjustmentServiceImpl service;
    private PayrollPeriod period;
    private PayrollPeriodItem source;

    @BeforeEach
    void setUp() {
        service = new PayrollAdjustmentServiceImpl(accessGuard, itemRepository, workspaceMemberRepository, auditLogService);
        when(accessGuard.requireWriter(ADMIN_ID, WORKSPACE_ID)).thenReturn(Workspace.builder().id(WORKSPACE_ID)
                .profileId("profile-1").status(WorkspaceStatus.ACTIVE).build());
        period = PayrollPeriod.builder().id(PERIOD_ID).workspaceId(WORKSPACE_ID).name("November 2026")
                .status(PayrollPeriodStatus.OPEN).build();
        when(accessGuard.loadPeriod(WORKSPACE_ID, PERIOD_ID)).thenAnswer(inv -> period);
        source = PayrollPeriodItem.builder().id("item-oct-1").payrollPeriodId("october").workspaceId(WORKSPACE_ID)
                .kind(PayrollPeriodItemKind.TASK).taskId("task-1").assigneeId(EDITOR_ID).valueVnd(new BigDecimal("500000"))
                .title("Cut A").brandName("Ronda").projectName("Tháng 10").build();
        when(itemRepository.findById("item-oct-1")).thenReturn(Optional.of(source));
        when(itemRepository.findBySourceItemIdAndKind("item-oct-1", PayrollPeriodItemKind.ADJUSTMENT)).thenReturn(Optional.empty());
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(true);
        when(itemRepository.saveAndFlush(any(PayrollPeriodItem.class))).thenAnswer(inv -> {
            PayrollPeriodItem item = inv.getArgument(0);
            item.setId("adj-1");
            return item;
        });
    }

    private static CreatePayrollAdjustmentRequest adjustment(String amount, String sourceItemId) {
        return CreatePayrollAdjustmentRequest.builder().userId(EDITOR_ID).amountVnd(new BigDecimal(amount))
                .reason("value raised after lock").sourceItemId(sourceItemId).build();
    }

    @Test
    void create_inAnOpenPeriod_writesAnAdjustmentRowCopyingTheSourcePath() {
        PayrollPeriodItemResponse response = service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID,
                adjustment("150000", "item-oct-1"));

        ArgumentCaptor<PayrollPeriodItem> saved = ArgumentCaptor.forClass(PayrollPeriodItem.class);
        verify(itemRepository).saveAndFlush(saved.capture());
        PayrollPeriodItem row = saved.getValue();
        assertEquals(PayrollPeriodItemKind.ADJUSTMENT, row.getKind());
        assertEquals(PERIOD_ID, row.getPayrollPeriodId());
        assertEquals(WORKSPACE_ID, row.getWorkspaceId());
        assertEquals(EDITOR_ID, row.getAssigneeId());
        assertEquals(0, new BigDecimal("150000").compareTo(row.getValueVnd()));
        assertEquals("value raised after lock", row.getReason());
        assertEquals("item-oct-1", row.getSourceItemId());
        assertEquals(null, row.getTaskId(), "an adjustment never holds the task's one TASK slot");
        assertEquals("Cut A", row.getTitle());
        assertEquals("Ronda", row.getBrandName());
        assertEquals(ADMIN_ID, row.getCreatedById());
        assertEquals("ADJUSTMENT", response.getKind());
        assertEquals("November 2026", response.getPeriodName());
        verify(accessGuard).lockPeriod(PERIOD_ID);
        verify(auditLogService).record(WORKSPACE_ID, "profile-1", ADMIN_ID, "payroll.adjustment_created",
                "PayrollPeriodItem", "adj-1");
    }

    /**
     * Review fix (ka-final): with a source item, the source item's period is held too — both periods, exclusive, in id order
     * ("november" < "october"), BEFORE the target and the source row are read — so its Unlock cannot delete the item under
     * this insert.
     */
    @Test
    void create_withASourceItem_holdsTheSourcePeriodToo_inIdOrder_beforeReading() {
        when(itemRepository.findPayrollPeriodIdOfItem("item-oct-1", WORKSPACE_ID)).thenReturn(Optional.of("october"));

        service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("150000", "item-oct-1"));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(accessGuard, itemRepository);
        order.verify(accessGuard).lockPeriod("november");
        order.verify(accessGuard).lockPeriod("october");
        order.verify(accessGuard).loadPeriod(WORKSPACE_ID, PERIOD_ID);
        order.verify(itemRepository).findById("item-oct-1");
        order.verify(itemRepository).saveAndFlush(any(PayrollPeriodItem.class));
    }

    @Test
    void create_sourceItemGoneOnceTheLocksAreHeld_isA404_notA1594() {
        when(itemRepository.findPayrollPeriodIdOfItem("item-oct-1", WORKSPACE_ID)).thenReturn(Optional.of("october"));
        when(itemRepository.findById("item-oct-1")).thenReturn(Optional.empty()); // its period was unlocked meanwhile

        AppException e = assertThrows(AppException.class,
                () -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("150000", "item-oct-1")));
        assertEquals(ErrorCode.NOT_FOUND, e.getErrorCode());
        verify(itemRepository, never()).saveAndFlush(any(PayrollPeriodItem.class));
    }

    @Test
    void create_negativeAmountWithoutSource_isAllowed() {
        assertDoesNotThrow(() -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("-200000", null)));
    }

    @Test
    void create_intoALockedOrClosedPeriod_is1604() {
        for (PayrollPeriodStatus status : new PayrollPeriodStatus[]{PayrollPeriodStatus.LOCKED, PayrollPeriodStatus.CLOSED}) {
            period.setStatus(status);
            AppException ex = assertThrows(AppException.class,
                    () -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("1", null)));
            assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN, ex.getErrorCode());
        }
        verify(itemRepository, never()).saveAndFlush(any());
    }

    @Test
    void create_zeroAmount_is1200() {
        AppException ex = assertThrows(AppException.class,
                () -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("0.00", null)));
        assertEquals(ErrorCode.PAYROLL_AMOUNT_INVALID, ex.getErrorCode());
    }

    @Test
    void create_sourceOfAnotherWorkspace_isAGeneric404() {
        source.setWorkspaceId("other-ws");
        AppException ex = assertThrows(AppException.class,
                () -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("1", "item-oct-1")));
        assertEquals(ErrorCode.NOT_FOUND, ex.getErrorCode());
    }

    @Test
    void create_sourceThatIsItselfAnAdjustment_is400() {
        source.setKind(PayrollPeriodItemKind.ADJUSTMENT);
        AppException ex = assertThrows(AppException.class,
                () -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("1", "item-oct-1")));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
    }

    /** H4: one make-up per source item. The very same one again is a retry; any other is refused. */
    @Test
    void create_secondAdjustmentForTheSameSource_sameIsARetry_otherIs1594() {
        PayrollPeriodItem existing = PayrollPeriodItem.builder().id("adj-0").payrollPeriodId(PERIOD_ID).workspaceId(WORKSPACE_ID)
                .kind(PayrollPeriodItemKind.ADJUSTMENT).assigneeId(EDITOR_ID).valueVnd(new BigDecimal("150000.00"))
                .reason("value raised after lock").sourceItemId("item-oct-1").build();
        when(itemRepository.findBySourceItemIdAndKind("item-oct-1", PayrollPeriodItemKind.ADJUSTMENT))
                .thenReturn(Optional.of(existing));

        PayrollPeriodItemResponse retry = service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID,
                adjustment("150000", "item-oct-1"));
        assertEquals("adj-0", retry.getId());

        AppException ex = assertThrows(AppException.class,
                () -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("150001", "item-oct-1")));
        assertEquals(ErrorCode.PAYROLL_ALREADY_PAID, ex.getErrorCode());
        verify(itemRepository, never()).saveAndFlush(any());
    }

    @Test
    void create_raceOnTheSourceUniqueIndex_is1594() {
        when(itemRepository.saveAndFlush(any(PayrollPeriodItem.class))).thenThrow(new DataIntegrityViolationException("dup"));
        AppException ex = assertThrows(AppException.class,
                () -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("1", "item-oct-1")));
        assertEquals(ErrorCode.PAYROLL_ALREADY_PAID, ex.getErrorCode());
    }

    /** H2: a removed editor is still made up to against their own snapshotted task; a stranger is not. */
    @Test
    void create_removedEditor_onlyAgainstTheirOwnSourceItem() {
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(false);

        assertDoesNotThrow(() -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("1", "item-oct-1")));
        AppException ex = assertThrows(AppException.class,
                () -> service.createAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, adjustment("1", null)));
        assertEquals(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    void delete_whileOpen_removesTheRow_andTheAuditIsBare() {
        PayrollPeriodItem adj = PayrollPeriodItem.builder().id("adj-9").payrollPeriodId(PERIOD_ID).workspaceId(WORKSPACE_ID)
                .kind(PayrollPeriodItemKind.ADJUSTMENT).assigneeId(EDITOR_ID).valueVnd(BigDecimal.ONE).reason("x").build();
        when(itemRepository.findById("adj-9")).thenReturn(Optional.of(adj));

        service.deleteAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, "adj-9");
        verify(itemRepository).delete(adj);

        doThrow(new IllegalStateException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        assertThrows(IllegalStateException.class, () -> service.deleteAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, "adj-9"),
                "the row is gone, so the audit must fail the transaction");
    }

    @Test
    void delete_aTaskRowOrAnotherPeriodsRow_is404_andALockedPeriod_is1604() {
        when(itemRepository.findById("item-oct-1")).thenReturn(Optional.of(source));
        AppException notFound = assertThrows(AppException.class,
                () -> service.deleteAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, "item-oct-1"));
        assertEquals(ErrorCode.NOT_FOUND, notFound.getErrorCode());

        period.setStatus(PayrollPeriodStatus.LOCKED);
        AppException locked = assertThrows(AppException.class,
                () -> service.deleteAdjustment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, "anything"));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN, locked.getErrorCode());
        verify(itemRepository, never()).delete(any());
    }
}
