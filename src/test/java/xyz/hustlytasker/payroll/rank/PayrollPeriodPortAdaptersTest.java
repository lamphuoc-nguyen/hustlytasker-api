package xyz.hustlytasker.payroll.rank;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.task.rank.PayrollCycleGateQuery.Closure;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A — the three {@code task.rank} adapters on the payroll side (plan §4.3), with mocked repositories:
 * what each answers for each period status, and that nothing crosses a workspace.
 */
@ExtendWith(MockitoExtension.class)
class PayrollPeriodPortAdaptersTest {

    private static final String WS = "ws-1";

    @Mock PayrollPeriodRepository payrollPeriodRepository;
    @Mock PayrollRepository payrollRepository;
    @Mock MonthlyRankRepository monthlyRankRepository;

    private static PayrollPeriod period(String id, String name, PayrollPeriodStatus status) {
        return PayrollPeriod.builder().id(id).workspaceId(WS).name(name).status(status).build();
    }

    // ---- PayrollPeriodQueryAdapter -------------------------------------------------------------------------------

    @Test
    void newestOpenPeriodId_isTheNewestOpenRow_orEmpty() {
        PayrollPeriodQueryAdapter adapter = new PayrollPeriodQueryAdapter(payrollPeriodRepository);
        when(payrollPeriodRepository.findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(WS, EnumSet.of(PayrollPeriodStatus.OPEN)))
                .thenReturn(Optional.of(period("p-oct", "October 2026", PayrollPeriodStatus.OPEN)));
        assertEquals(Optional.of("p-oct"), adapter.newestOpenPeriodId(WS));

        when(payrollPeriodRepository.findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc("ws-empty", EnumSet.of(PayrollPeriodStatus.OPEN)))
                .thenReturn(Optional.empty());
        assertTrue(adapter.newestOpenPeriodId("ws-empty").isEmpty());
        assertTrue(adapter.newestOpenPeriodId(null).isEmpty());
    }

    @Test
    void stateOf_readsTheStatusInsideTheWorkspaceOnly() {
        PayrollPeriodQueryAdapter adapter = new PayrollPeriodQueryAdapter(payrollPeriodRepository);
        when(payrollPeriodRepository.findByIdAndWorkspaceId("p-sep", WS))
                .thenReturn(Optional.of(period("p-sep", "September 2026", PayrollPeriodStatus.CLOSED)));
        when(payrollPeriodRepository.findByIdAndWorkspaceId("p-sep", "ws-other")).thenReturn(Optional.empty());

        PayrollPeriodQuery.PeriodState state = adapter.stateOf("p-sep", WS).orElseThrow();
        assertEquals(new PayrollPeriodQuery.PeriodState("p-sep", "September 2026", PayrollPeriodQuery.PeriodStatus.CLOSED), state);
        assertTrue(state.status().isLockedOrClosed());
        assertTrue(adapter.stateOf("p-sep", "ws-other").isEmpty(), "another workspace's period is unknown (1603)");
        assertTrue(adapter.stateOf(null, WS).isEmpty());
    }

    @Test
    void listPeriods_mapsEveryStatus_inTheRepositoryOrder() {
        PayrollPeriodQueryAdapter adapter = new PayrollPeriodQueryAdapter(payrollPeriodRepository);
        when(payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(WS)).thenReturn(List.of(
                period("p3", "November 2026", PayrollPeriodStatus.OPEN),
                period("p2", "October 2026", PayrollPeriodStatus.LOCKED),
                period("p1", "September 2026", PayrollPeriodStatus.CLOSED)));

        assertEquals(List.of(
                new PayrollPeriodQuery.PeriodRef("p3", "November 2026", PayrollPeriodQuery.PeriodStatus.OPEN),
                new PayrollPeriodQuery.PeriodRef("p2", "October 2026", PayrollPeriodQuery.PeriodStatus.LOCKED),
                new PayrollPeriodQuery.PeriodRef("p1", "September 2026", PayrollPeriodQuery.PeriodStatus.CLOSED)),
                adapter.listPeriods(WS));
        assertEquals(List.of(), adapter.listPeriods(null));
        for (PayrollPeriodStatus status : PayrollPeriodStatus.values()) {
            assertEquals(status.name(), PayrollPeriodQueryAdapter.toPortStatus(status).name());
        }
    }

    // ---- PayrollCycleGateQueryAdapter ----------------------------------------------------------------------------

    @Test
    void moneyGate_lockedOrClosedPeriodFreezesEveryTask() {
        PayrollCycleGateQueryAdapter gate = new PayrollCycleGateQueryAdapter(payrollPeriodRepository, payrollRepository);
        when(payrollPeriodRepository.findById("p-locked")).thenReturn(Optional.of(period("p-locked", "L", PayrollPeriodStatus.LOCKED)));
        when(payrollPeriodRepository.findById("p-closed")).thenReturn(Optional.of(period("p-closed", "C", PayrollPeriodStatus.CLOSED)));

        assertEquals(Optional.of(Closure.CYCLE_LOCKED), gate.moneyEditClosure("p-locked", "ed"));
        assertEquals(Optional.of(Closure.CYCLE_LOCKED), gate.moneyEditClosure("p-closed", null));
        verify(payrollRepository, never()).existsByPayrollPeriodIdAndUserIdAndStatus(anyString(), anyString(), anyString());
    }

    @Test
    void moneyGate_openPeriodFreezesOnlyAPaidAssignee() {
        PayrollCycleGateQueryAdapter gate = new PayrollCycleGateQueryAdapter(payrollPeriodRepository, payrollRepository);
        when(payrollPeriodRepository.findById("p-open")).thenReturn(Optional.of(period("p-open", "O", PayrollPeriodStatus.OPEN)));
        when(payrollRepository.existsByPayrollPeriodIdAndUserIdAndStatus("p-open", "paid-ed", Payroll.STATUS_PAID)).thenReturn(true);
        when(payrollRepository.existsByPayrollPeriodIdAndUserIdAndStatus("p-open", "other-ed", Payroll.STATUS_PAID)).thenReturn(false);

        assertEquals(Optional.of(Closure.ASSIGNEE_PAID), gate.moneyEditClosure("p-open", "paid-ed"));
        assertEquals(Optional.empty(), gate.moneyEditClosure("p-open", "other-ed"));
        assertEquals(Optional.empty(), gate.moneyEditClosure("p-open", null), "an unassigned task is frozen only by the period");
    }

    @Test
    void moneyGate_aTaskWithoutPeriodOrAnUnknownPeriodIsNeverFrozen() {
        PayrollCycleGateQueryAdapter gate = new PayrollCycleGateQueryAdapter(payrollPeriodRepository, payrollRepository);
        assertEquals(Optional.empty(), gate.moneyEditClosure(null, "ed"));
        verifyNoInteractions(payrollPeriodRepository, payrollRepository);

        when(payrollPeriodRepository.findById("gone")).thenReturn(Optional.empty());
        when(payrollRepository.existsByPayrollPeriodIdAndUserIdAndStatus("gone", "ed", Payroll.STATUS_PAID)).thenReturn(false);
        assertEquals(Optional.empty(), gate.moneyEditClosure("gone", "ed"));
    }

    // ---- MonthlyRankQueryAdapter --------------------------------------------------------------------------------

    @Test
    void latestRank_isTheUsersRowInTheNewestLockedOrClosedPeriod() {
        MonthlyRankQueryAdapter adapter = new MonthlyRankQueryAdapter(monthlyRankRepository, payrollPeriodRepository);
        EnumSet<PayrollPeriodStatus> graded = EnumSet.of(PayrollPeriodStatus.LOCKED, PayrollPeriodStatus.CLOSED);
        when(payrollPeriodRepository.findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(WS, graded))
                .thenReturn(Optional.of(period("p-graded", "September 2026", PayrollPeriodStatus.LOCKED)));
        when(monthlyRankRepository.findByPayrollPeriodIdAndUserId("p-graded", "ed-d"))
                .thenReturn(Optional.of(MonthlyRank.builder().userId("ed-d").rank("D").build()));
        when(monthlyRankRepository.findByPayrollPeriodIdAndUserId("p-graded", "ed-idle")).thenReturn(Optional.empty());

        assertEquals("D", adapter.latestRankFor("ed-d", WS));
        assertNull(adapter.latestRankFor("ed-idle", WS), "no row in the newest graded period: no rank");
    }

    @Test
    void latestRank_isNullWithoutAnyGradedPeriod() {
        MonthlyRankQueryAdapter adapter = new MonthlyRankQueryAdapter(monthlyRankRepository, payrollPeriodRepository);
        when(payrollPeriodRepository.findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(any(), any()))
                .thenReturn(Optional.empty());
        assertNull(adapter.latestRankFor("ed", WS));
        verifyNoInteractions(monthlyRankRepository);
    }
}
