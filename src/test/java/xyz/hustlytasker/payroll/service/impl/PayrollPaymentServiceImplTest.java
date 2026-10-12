package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.payroll.dto.request.RecordPayrollPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayoutCurrencyResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A — pure Mockito, {@link PayrollPaymentServiceImpl}: Record payment on a period (Q1=B computed base,
 * override + reason 1607, Q4=B conversion and rounding, VQ-04 retry/1594, re-pay after a revert, H2 recipient), Revert
 * payment keeping the row (Q5=A), and the V65 payout-currency choice.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollPaymentServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String PERIOD_ID = "period-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_ID = "editor-1";

    @Mock private PayrollAccessGuard accessGuard;
    @Mock private PayrollRepository payrollRepository;
    @Mock private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Mock private MonthlyBonusRepository monthlyBonusRepository;
    @Mock private PayoutCurrencyRepository payoutCurrencyRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private FxRateService fxRateService;
    @Mock private AuditLogService auditLogService;

    private PayrollPaymentServiceImpl service;
    private PayrollPeriod period;
    private final List<PayrollPeriodItem> items = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-10-12T10:00:00Z"), ZoneId.of("UTC"));
        service = new PayrollPaymentServiceImpl(accessGuard, payrollRepository, payrollPeriodItemRepository,
                monthlyBonusRepository, payoutCurrencyRepository, workspaceMemberRepository, fxRateService, auditLogService,
                clock);
        Workspace workspace = Workspace.builder().id(WORKSPACE_ID).name("Agency").profileId("profile-1")
                .status(WorkspaceStatus.ACTIVE).build();
        when(accessGuard.requireWriter(ADMIN_ID, WORKSPACE_ID)).thenReturn(workspace);
        period = PayrollPeriod.builder().id(PERIOD_ID).workspaceId(WORKSPACE_ID).name("October 2026")
                .status(PayrollPeriodStatus.LOCKED).build();
        when(accessGuard.loadPeriod(WORKSPACE_ID, PERIOD_ID)).thenAnswer(inv -> period);
        when(fxRateService.current()).thenReturn(new FxRates(
                Map.of(BillingCurrency.USD, new BigDecimal("26000"), BillingCurrency.AUD, new BigDecimal("17000")),
                Instant.parse("2026-10-12T09:00:00Z"), true));
        when(payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(
                WORKSPACE_ID, PERIOD_ID, EDITOR_ID)).thenReturn(items);
        when(monthlyBonusRepository.findByPayrollPeriodIdAndUserId(PERIOD_ID, EDITOR_ID)).thenReturn(Optional.empty());
        when(payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(PERIOD_ID, EDITOR_ID, Payroll.STATUS_PAID))
                .thenReturn(Optional.empty());
        when(payrollRepository.findByWorkspaceIdAndPayrollPeriodIdAndUserIdOrderByCreatedAtDesc(WORKSPACE_ID, PERIOD_ID,
                EDITOR_ID)).thenReturn(List.of());
        when(payrollRepository.saveAndFlush(any(Payroll.class))).thenAnswer(inv -> {
            Payroll p = inv.getArgument(0);
            if (p.getId() == null) {
                p.setId("payroll-new");
            }
            return p;
        });
        when(payoutCurrencyRepository.findByWorkspaceIdAndUserId(WORKSPACE_ID, EDITOR_ID)).thenReturn(Optional.empty());
    }

    private void givenItem(PayrollPeriodItemKind kind, String value) {
        items.add(PayrollPeriodItem.builder().id("item-" + items.size()).payrollPeriodId(PERIOD_ID).workspaceId(WORKSPACE_ID)
                .kind(kind).taskId(kind == PayrollPeriodItemKind.TASK ? "task-" + items.size() : null)
                .assigneeId(EDITOR_ID).valueVnd(new BigDecimal(value)).build());
    }

    private void givenBonus(String amount) {
        when(monthlyBonusRepository.findByPayrollPeriodIdAndUserId(PERIOD_ID, EDITOR_ID)).thenReturn(Optional.of(
                MonthlyBonus.builder().id("bonus-1").userId(EDITOR_ID).workspaceId(WORKSPACE_ID).payrollPeriodId(PERIOD_ID)
                        .rank(1).revenue(BigDecimal.TEN).bonusAmount(new BigDecimal(amount)).build()));
    }

    private void givenPayoutCurrency(String code) {
        when(payoutCurrencyRepository.findByWorkspaceIdAndUserId(WORKSPACE_ID, EDITOR_ID)).thenReturn(Optional.of(
                PayoutCurrency.builder().id("pc-1").workspaceId(WORKSPACE_ID).userId(EDITOR_ID).currency(code).build()));
    }

    private static RecordPayrollPaymentRequest pay(String override, String reason) {
        return RecordPayrollPaymentRequest.builder().userId(EDITOR_ID)
                .baseOverride(override != null ? new BigDecimal(override) : null).overrideReason(reason).build();
    }

    private Payroll paidRow(String base, String bonus, String total, String currency) {
        return Payroll.builder().id("payroll-paid").userId(EDITOR_ID).workspaceId(WORKSPACE_ID).payrollPeriodId(PERIOD_ID)
                .baseSalary(new BigDecimal(base)).bonus(new BigDecimal(bonus)).totalAmount(new BigDecimal(total))
                .computedBase(new BigDecimal(base)).payoutCurrency(currency).payoutAmount(new BigDecimal(total))
                .payoutRate(BigDecimal.ONE).status(Payroll.STATUS_PAID).paidAt(LocalDateTime.of(2026, 10, 1, 8, 0)).build();
    }

    // ---------------------------------------------------------------------------------------- computed figures (pure)

    @Test
    void computeFigures_withoutOverride_recordsTheComputedBase_andDropsAnyReason() {
        PayrollPaymentServiceImpl.PaymentFigures f = PayrollPaymentServiceImpl.computeFigures(new BigDecimal("1500000"), null,
                "ignored", new BigDecimal("150000"), BillingCurrency.VND, BigDecimal.ONE);

        assertEquals(0, new BigDecimal("1500000").compareTo(f.base()));
        assertEquals(0, new BigDecimal("1650000").compareTo(f.total()));
        assertNull(f.overrideReason(), "no override, no reason stored");
        assertEquals(0, new BigDecimal("1650000").compareTo(f.payoutAmount()));
        assertEquals(0, BigDecimal.ONE.compareTo(f.payoutRate()));
    }

    @Test
    void computeFigures_overrideEqualToComputed_needsNoReason() {
        PayrollPaymentServiceImpl.PaymentFigures f = PayrollPaymentServiceImpl.computeFigures(new BigDecimal("100.00"),
                new BigDecimal("100"), null, BigDecimal.ZERO, BillingCurrency.VND, BigDecimal.ONE);
        assertNull(f.overrideReason());
        assertEquals(0, new BigDecimal("100").compareTo(f.base()));
    }

    @Test
    void computeFigures_overrideDifferentWithoutReason_is1607_blankReasonToo() {
        AppException none = assertThrows(AppException.class, () -> PayrollPaymentServiceImpl.computeFigures(
                new BigDecimal("100"), new BigDecimal("90"), null, BigDecimal.ZERO, BillingCurrency.VND, BigDecimal.ONE));
        assertEquals(ErrorCode.PAYROLL_BASE_OVERRIDE_NEEDS_REASON, none.getErrorCode());
        AppException blank = assertThrows(AppException.class, () -> PayrollPaymentServiceImpl.computeFigures(
                new BigDecimal("100"), new BigDecimal("90"), "   ", BigDecimal.ZERO, BillingCurrency.VND, BigDecimal.ONE));
        assertEquals(ErrorCode.PAYROLL_BASE_OVERRIDE_NEEDS_REASON, blank.getErrorCode());
    }

    @Test
    void computeFigures_overrideWithReason_keepsBothFiguresAndTheTrimmedReason() {
        PayrollPaymentServiceImpl.PaymentFigures f = PayrollPaymentServiceImpl.computeFigures(new BigDecimal("100"),
                new BigDecimal("120"), "  agreed by phone ", new BigDecimal("5"), BillingCurrency.VND, BigDecimal.ONE);
        assertEquals(0, new BigDecimal("100").compareTo(f.computedBase()));
        assertEquals(0, new BigDecimal("120").compareTo(f.base()));
        assertEquals("agreed by phone", f.overrideReason());
        assertEquals(0, new BigDecimal("125").compareTo(f.total()));
    }

    @Test
    void computeFigures_negativeComputedBaseWithoutOverride_is1200() {
        AppException ex = assertThrows(AppException.class, () -> PayrollPaymentServiceImpl.computeFigures(
                new BigDecimal("-50"), null, null, BigDecimal.ZERO, BillingCurrency.VND, BigDecimal.ONE));
        assertEquals(ErrorCode.PAYROLL_AMOUNT_INVALID, ex.getErrorCode());
    }

    /** Q4=B: a foreign-currency editor is paid the dong total divided by the payment day's rate, to the cent (HALF_UP). */
    @Test
    void computeFigures_q4ForeignCurrency_isTheDongTotalAtTheRate_roundedToCents() {
        PayrollPaymentServiceImpl.PaymentFigures exact = PayrollPaymentServiceImpl.computeFigures(new BigDecimal("2600000"),
                null, null, BigDecimal.ZERO, BillingCurrency.USD, new BigDecimal("26000"));
        assertEquals(0, new BigDecimal("100.00").compareTo(exact.payoutAmount()));
        assertEquals(0, new BigDecimal("26000").compareTo(exact.payoutRate()));

        // 1,000,000 / 26,300 = 38.0228… -> 38.02 ; 1,000,000 / 26,315 = 38.0011… -> 38.00
        assertEquals(new BigDecimal("38.02"), PayrollPaymentServiceImpl.computeFigures(new BigDecimal("1000000"), null, null,
                BigDecimal.ZERO, BillingCurrency.USD, new BigDecimal("26300")).payoutAmount());
        assertEquals(new BigDecimal("38.00"), PayrollPaymentServiceImpl.computeFigures(new BigDecimal("1000000"), null, null,
                BigDecimal.ZERO, BillingCurrency.USD, new BigDecimal("26315")).payoutAmount());
        // Half-up at the cent: 130 / 26,000 = 0.005 exactly -> 0.01
        assertEquals(new BigDecimal("0.01"), PayrollPaymentServiceImpl.computeFigures(new BigDecimal("130"), null, null,
                BigDecimal.ZERO, BillingCurrency.USD, new BigDecimal("26000")).payoutAmount());
    }

    @Test
    void computeFigures_dongHasNoCents_theDongPayoutIsRoundedHalfUpToWholeDong() {
        PayrollPaymentServiceImpl.PaymentFigures f = PayrollPaymentServiceImpl.computeFigures(new BigDecimal("1234567"), null,
                null, new BigDecimal("61728.5"), BillingCurrency.VND, new BigDecimal("999"));
        assertEquals(0, new BigDecimal("1296295.5").compareTo(f.total()), "the dong total keeps its fraction");
        assertEquals(new BigDecimal("1296296"), f.payoutAmount());
        assertEquals(0, BigDecimal.ONE.compareTo(f.payoutRate()), "dong is always at 1, whatever rate is passed");
    }

    // --------------------------------------------------------------------------------------------------- record payment

    @Test
    void record_notAWriter_throwsBeforeTouchingThePeriod() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED)).when(accessGuard).requireWriter(ADMIN_ID, WORKSPACE_ID);

        assertThrows(AppException.class, () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null)));
        verify(accessGuard, never()).lockPeriod(anyString());
        verifyNoInteractions(payrollRepository, auditLogService);
    }

    @Test
    void record_openPeriod_is1355_nothingWritten() {
        period.setStatus(PayrollPeriodStatus.OPEN);
        givenItem(PayrollPeriodItemKind.ADJUSTMENT, "100");

        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null)));
        assertEquals(ErrorCode.PAYROLL_CYCLE_NOT_LOCKED, ex.getErrorCode());
        verify(payrollRepository, never()).saveAndFlush(any());
    }

    /** The advisory lock comes before the period read: the status checked is the committed one. */
    @Test
    void record_takesThePeriodLockBeforeReadingThePeriod() {
        givenItem(PayrollPeriodItemKind.TASK, "100");

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null));

        InOrder order = inOrder(accessGuard, payrollRepository);
        order.verify(accessGuard).requireWriter(ADMIN_ID, WORKSPACE_ID);
        order.verify(accessGuard).lockPeriod(PERIOD_ID);
        order.verify(accessGuard).loadPeriod(WORKSPACE_ID, PERIOD_ID);
        order.verify(payrollRepository).saveAndFlush(any(Payroll.class));
    }

    /** Q1=B: computedBase = Σ TASK + ADJUSTMENT items; bonus from MonthlyBonus; one audit row. */
    @Test
    void record_lockedPeriod_computesBaseFromTheItems_addsTheBonus_andAudits() {
        givenItem(PayrollPeriodItemKind.TASK, "1000000");
        givenItem(PayrollPeriodItemKind.TASK, "500000");
        givenItem(PayrollPeriodItemKind.ADJUSTMENT, "-200000");
        givenBonus("130000");

        PayrollResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null));

        ArgumentCaptor<Payroll> saved = ArgumentCaptor.forClass(Payroll.class);
        verify(payrollRepository).saveAndFlush(saved.capture());
        Payroll row = saved.getValue();
        assertEquals(PERIOD_ID, row.getPayrollPeriodId());
        assertEquals(WORKSPACE_ID, row.getWorkspaceId());
        assertEquals("profile-1", row.getProfileId());
        assertEquals(0, new BigDecimal("1300000").compareTo(row.getComputedBase()));
        assertEquals(0, new BigDecimal("1300000").compareTo(row.getBaseSalary()));
        assertEquals(0, new BigDecimal("130000").compareTo(row.getBonus()));
        assertEquals(0, new BigDecimal("1430000").compareTo(row.getTotalAmount()));
        assertEquals("VND", row.getPayoutCurrency());
        assertEquals(0, new BigDecimal("1430000").compareTo(row.getPayoutAmount()));
        assertEquals(Payroll.STATUS_PAID, row.getStatus());
        assertEquals(LocalDateTime.of(2026, 10, 12, 10, 0), row.getPaidAt());
        assertNull(row.getBaseOverrideReason());
        assertEquals("October 2026", response.getPeriodName());
        assertEquals(new BigDecimal("1430000"), response.getTotalAmount(), "responses carry no 30-place zeros");
        verify(auditLogService).record(WORKSPACE_ID, "profile-1", ADMIN_ID, "payroll.payment_confirmed", "Payroll",
                "payroll-new");
    }

    @Test
    void record_closedPeriod_isPayable() {
        period.setStatus(PayrollPeriodStatus.CLOSED);
        givenItem(PayrollPeriodItemKind.TASK, "100");

        PayrollResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null));

        assertEquals(Payroll.STATUS_PAID, response.getStatus());
    }

    /** H2: the recipient comes from the snapshot — membership is never asked. */
    @Test
    void record_aRemovedEditorInTheSnapshotIsPaid_membershipIsNotChecked() {
        givenItem(PayrollPeriodItemKind.TASK, "100");

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null));

        verifyNoInteractions(workspaceMemberRepository);
        verify(payrollRepository).saveAndFlush(any(Payroll.class));
    }

    @Test
    void record_someoneNotInTheSnapshot_is1199() {
        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay("100", "made up")));
        assertEquals(ErrorCode.PAYROLL_NO_COMPLETED_TASKS, ex.getErrorCode());
        verify(payrollRepository, never()).saveAndFlush(any());
    }

    @Test
    void record_overrideWithoutReason_is1607_nothingWritten() {
        givenItem(PayrollPeriodItemKind.TASK, "100");

        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay("90", null)));
        assertEquals(ErrorCode.PAYROLL_BASE_OVERRIDE_NEEDS_REASON, ex.getErrorCode());
        verify(payrollRepository, never()).saveAndFlush(any());
    }

    @Test
    void record_overrideWithReason_storesTheComputedAndTheRecordedBase() {
        givenItem(PayrollPeriodItemKind.TASK, "100");

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay("90", "one cut was redone for free"));

        verify(payrollRepository).saveAndFlush(argThat(p -> p.getComputedBase().compareTo(new BigDecimal("100")) == 0
                && p.getBaseSalary().compareTo(new BigDecimal("90")) == 0
                && "one cut was redone for free".equals(p.getBaseOverrideReason())
                && p.getTotalAmount().compareTo(new BigDecimal("90")) == 0));
    }

    @Test
    void record_negativeOverride_is1200() {
        givenItem(PayrollPeriodItemKind.TASK, "100");
        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay("-1", "x")));
        assertEquals(ErrorCode.PAYROLL_AMOUNT_INVALID, ex.getErrorCode());
    }

    /** Q4=B through the service: the member's currency, today's rate stored, the payout converted from the dong total. */
    @Test
    void record_foreignCurrencyEditor_isPaidTheDongTotalAtTodaysRate_andTheRateIsStored() {
        givenItem(PayrollPeriodItemKind.TASK, "2600000");
        givenPayoutCurrency("USD");

        PayrollResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null));

        assertEquals("USD", response.getPayoutCurrency());
        assertEquals(0, new BigDecimal("100.00").compareTo(response.getPayoutAmount()));
        assertEquals(0, new BigDecimal("26000").compareTo(response.getPayoutRate()));
        assertEquals(0, new BigDecimal("2600000").compareTo(response.getTotalAmount()));
    }

    /** VQ-04: the same figures again is a retry — the stored row back, nothing written, no second audit row. */
    @Test
    void record_sameFiguresWhilePaid_returnsTheStoredRow_noWriteNoAudit() {
        givenItem(PayrollPeriodItemKind.TASK, "100");
        Payroll stored = paidRow("100.000000", "0", "100", "VND");
        when(payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(PERIOD_ID, EDITOR_ID, Payroll.STATUS_PAID))
                .thenReturn(Optional.of(stored));

        PayrollResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null));

        assertEquals("payroll-paid", response.getId());
        verify(payrollRepository, never()).saveAndFlush(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void record_differentFiguresWhilePaid_is1594() {
        givenItem(PayrollPeriodItemKind.TASK, "100");
        when(payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(PERIOD_ID, EDITOR_ID, Payroll.STATUS_PAID))
                .thenReturn(Optional.of(paidRow("100", "0", "100", "VND")));

        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay("80", "less")));
        assertEquals(ErrorCode.PAYROLL_ALREADY_PAID, ex.getErrorCode());
        verify(payrollRepository, never()).saveAndFlush(any());
    }

    @Test
    void record_paidInAnotherCurrency_counts_asDifferentFigures_1594() {
        givenItem(PayrollPeriodItemKind.TASK, "100");
        givenPayoutCurrency("USD");
        when(payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(PERIOD_ID, EDITOR_ID, Payroll.STATUS_PAID))
                .thenReturn(Optional.of(paidRow("100", "0", "100", "VND")));

        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null)));
        assertEquals(ErrorCode.PAYROLL_ALREADY_PAID, ex.getErrorCode());
    }

    /** Q5=A: after a revert, a new PAID row is written beside the REVERTED one (which is never reused). */
    @Test
    void record_afterARevert_writesANewPaidRow() {
        givenItem(PayrollPeriodItemKind.TASK, "100");
        Payroll reverted = paidRow("100", "0", "100", "VND");
        reverted.setStatus(Payroll.STATUS_REVERTED);
        reverted.setRevertedAt(LocalDateTime.of(2026, 10, 2, 8, 0));
        when(payrollRepository.findByWorkspaceIdAndPayrollPeriodIdAndUserIdOrderByCreatedAtDesc(WORKSPACE_ID, PERIOD_ID,
                EDITOR_ID)).thenReturn(List.of(reverted));

        PayrollResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null));

        assertEquals("payroll-new", response.getId());
        assertEquals(Payroll.STATUS_REVERTED, reverted.getStatus(), "the reverted row is left as it was");
    }

    @Test
    void record_aLegacyUnpaidRowIsUpgradedInPlace() {
        givenItem(PayrollPeriodItemKind.TASK, "100");
        Payroll legacy = Payroll.builder().id("legacy-unpaid").userId(EDITOR_ID).workspaceId(WORKSPACE_ID)
                .payrollPeriodId(PERIOD_ID).totalAmount(BigDecimal.ZERO).status(Payroll.STATUS_UNPAID).build();
        when(payrollRepository.findByWorkspaceIdAndPayrollPeriodIdAndUserIdOrderByCreatedAtDesc(WORKSPACE_ID, PERIOD_ID,
                EDITOR_ID)).thenReturn(List.of(legacy));

        PayrollResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null));

        assertEquals("legacy-unpaid", response.getId());
        assertEquals(Payroll.STATUS_PAID, legacy.getStatus());
    }

    @Test
    void record_auditFailure_doesNotUndoThePayment() {
        givenItem(PayrollPeriodItemKind.TASK, "100");
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        PayrollResponse response = assertDoesNotThrow(
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null)));
        assertEquals(Payroll.STATUS_PAID, response.getStatus());
    }

    @Test
    void record_uniqueViolationBackstop_is1594() {
        givenItem(PayrollPeriodItemKind.TASK, "100");
        when(payrollRepository.saveAndFlush(any(Payroll.class))).thenThrow(new DataIntegrityViolationException("dup"));

        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, pay(null, null)));
        assertEquals(ErrorCode.PAYROLL_ALREADY_PAID, ex.getErrorCode());
    }

    // --------------------------------------------------------------------------------------------------- revert payment

    /** Q5=A: the row stays, REVERTED with who, when and why; nothing is deleted. */
    @Test
    void revert_marksThePaidRowReverted_keepsIt_andAudits() {
        Payroll stored = paidRow("100", "0", "100", "VND");
        when(payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(PERIOD_ID, EDITOR_ID, Payroll.STATUS_PAID))
                .thenReturn(Optional.of(stored));

        PayrollResponse response = service.revertPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, EDITOR_ID, "  wrong base ");

        assertSame(stored, captureSaved());
        assertEquals(Payroll.STATUS_REVERTED, stored.getStatus());
        assertEquals(LocalDateTime.of(2026, 10, 12, 10, 0), stored.getRevertedAt());
        assertEquals(ADMIN_ID, stored.getRevertedById());
        assertEquals("wrong base", stored.getRevertReason());
        assertNotNull(stored.getPaidAt(), "the payment stamp stays");
        assertEquals(Payroll.STATUS_REVERTED, response.getStatus());
        verify(payrollRepository, never()).delete(any());
        verify(auditLogService).record(WORKSPACE_ID, "profile-1", ADMIN_ID, "payroll.payment_reverted", "Payroll",
                "payroll-paid");
        InOrder order = inOrder(accessGuard);
        order.verify(accessGuard).lockPeriod(PERIOD_ID);
        order.verify(accessGuard).loadPeriod(WORKSPACE_ID, PERIOD_ID);
    }

    @Test
    void revert_inAClosedPeriod_isAllowed() {
        period.setStatus(PayrollPeriodStatus.CLOSED);
        when(payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(PERIOD_ID, EDITOR_ID, Payroll.STATUS_PAID))
                .thenReturn(Optional.of(paidRow("100", "0", "100", "VND")));

        assertEquals(Payroll.STATUS_REVERTED,
                service.revertPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, EDITOR_ID, "late payment was wrong").getStatus());
    }

    @Test
    void revert_noPaidRow_is1201() {
        AppException ex = assertThrows(AppException.class,
                () -> service.revertPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, EDITOR_ID, "why"));
        assertEquals(ErrorCode.PAYROLL_PAYMENT_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    void revert_blankReason_isRefusedBeforeTheLock() {
        AppException ex = assertThrows(AppException.class,
                () -> service.revertPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, EDITOR_ID, "  "));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        verify(accessGuard, never()).lockPeriod(anyString());
    }

    /** P7 F1 (a): the REVERTED row is its own trace now, so a failing audit no longer undoes the revert. */
    @Test
    void revert_auditFailure_isBestEffort() {
        when(payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(PERIOD_ID, EDITOR_ID, Payroll.STATUS_PAID))
                .thenReturn(Optional.of(paidRow("100", "0", "100", "VND")));
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        assertDoesNotThrow(() -> service.revertPayment(ADMIN_ID, WORKSPACE_ID, PERIOD_ID, EDITOR_ID, "why"));
    }

    private Payroll captureSaved() {
        ArgumentCaptor<Payroll> saved = ArgumentCaptor.forClass(Payroll.class);
        verify(payrollRepository).saveAndFlush(saved.capture());
        return saved.getValue();
    }

    // ------------------------------------------------------------------------------------------- V65 payout currency

    @Test
    void setPayoutCurrency_createsTheMembersChoice() {
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(true);
        when(payoutCurrencyRepository.save(any(PayoutCurrency.class))).thenAnswer(inv -> {
            PayoutCurrency pc = inv.getArgument(0);
            if (pc.getId() == null) {
                pc.setId("pc-1");
            }
            return pc;
        });

        PayoutCurrencyResponse response = service.setPayoutCurrency(ADMIN_ID, WORKSPACE_ID, EDITOR_ID, "eur");

        assertEquals("EUR", response.getCurrency());
        verify(payoutCurrencyRepository).save(argThat(pc ->
                WORKSPACE_ID.equals(pc.getWorkspaceId()) && EDITOR_ID.equals(pc.getUserId()) && "EUR".equals(pc.getCurrency())));
    }

    @Test
    void setPayoutCurrency_notAMember_is1117() {
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(false);

        AppException ex = assertThrows(AppException.class,
                () -> service.setPayoutCurrency(ADMIN_ID, WORKSPACE_ID, EDITOR_ID, "USD"));
        assertEquals(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND, ex.getErrorCode());
        verify(payoutCurrencyRepository, never()).save(any());
    }

    @Test
    void setPayoutCurrency_unsupported_is1512() {
        AppException ex = assertThrows(AppException.class,
                () -> service.setPayoutCurrency(ADMIN_ID, WORKSPACE_ID, EDITOR_ID, "JPY"));
        assertEquals(ErrorCode.PAYROLL_CURRENCY_UNSUPPORTED, ex.getErrorCode());
        verify(payoutCurrencyRepository, never()).save(any());
        verify(workspaceMemberRepository, never()).existsByUserIdAndWorkspaceId(eq(EDITOR_ID), anyString());
    }
}
