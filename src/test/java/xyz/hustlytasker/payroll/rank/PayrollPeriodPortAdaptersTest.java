package xyz.hustlytasker.payroll.rank;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.task.rank.PayrollCycleGateQuery.Closure;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A — the {@code task.rank} adapters on the payroll side (plan §4.3), with mocked repositories:
 * what each answers for each period status, and that nothing crosses a workspace.
 */
@ExtendWith(MockitoExtension.class)
class PayrollPeriodPortAdaptersTest {

    private static final String WS = "ws-1";

    @Mock PayrollPeriodRepository payrollPeriodRepository;
    @Mock xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Mock PayrollRepository payrollRepository;

    private static PayrollPeriod period(String id, String name, PayrollPeriodStatus status) {
        return PayrollPeriod.builder().id(id).workspaceId(WS).name(name).status(status).build();
    }

    // ---- PayrollPeriodQueryAdapter -------------------------------------------------------------------------------

    @Test
    void newestOpenPeriodId_isTheNewestOpenRow_orEmpty() {
        PayrollPeriodQueryAdapter adapter = new PayrollPeriodQueryAdapter(payrollPeriodRepository, payrollPeriodItemRepository);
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
        PayrollPeriodQueryAdapter adapter = new PayrollPeriodQueryAdapter(payrollPeriodRepository, payrollPeriodItemRepository);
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
    void snapshotHolds_onlyWhenTheTaskItemIsOfThatPeriod() {
        PayrollPeriodQueryAdapter adapter = new PayrollPeriodQueryAdapter(payrollPeriodRepository, payrollPeriodItemRepository);
        when(payrollPeriodItemRepository.findByTaskIdAndKind("t-1", xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.TASK))
                .thenReturn(Optional.of(xyz.hustlytasker.payroll.entity.PayrollPeriodItem.builder().id("i-1")
                        .payrollPeriodId("p-sep").taskId("t-1").build()));
        when(payrollPeriodItemRepository.findByTaskIdAndKind("t-2", xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind.TASK))
                .thenReturn(Optional.empty());

        assertTrue(adapter.snapshotHolds("p-sep", "t-1"));
        assertTrue(!adapter.snapshotHolds("p-oct", "t-1"), "the item is another period's");
        assertTrue(!adapter.snapshotHolds("p-sep", "t-2"), "no item");
        assertTrue(!adapter.snapshotHolds(null, "t-1"));
        assertTrue(!adapter.snapshotHolds("p-sep", null));
    }

    @Test
    void listPeriods_mapsEveryStatus_inTheRepositoryOrder() {
        PayrollPeriodQueryAdapter adapter = new PayrollPeriodQueryAdapter(payrollPeriodRepository, payrollPeriodItemRepository);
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

    // Round A2 (owner Q6, 2026-10-12): the MonthlyRankQueryAdapter tests are gone with the adapter (rank grading removed).
}
