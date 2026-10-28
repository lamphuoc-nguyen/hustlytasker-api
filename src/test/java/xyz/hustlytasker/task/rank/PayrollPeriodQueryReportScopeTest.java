package xyz.hustlytasker.task.rank;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.PeriodRef;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.PeriodState;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.PeriodStatus;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.ReportScope;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round B (plan §4.6, kb-analytics 2026-10-13) — {@link PayrollPeriodQuery#reportScope}, the ONE period rule of every report
 * (analytics, leaderboard, production analytics, MCP report tools, task export). Pure: a fake port with a fixed period list
 * (newest first, as the adapter answers).
 */
class PayrollPeriodQueryReportScopeTest {

    private static final String WS = "ws-1";

    /** The adapter's contract: {@code listPeriods} newest first; {@code stateOf} only for this workspace's periods. */
    private static PayrollPeriodQuery port(List<PeriodRef> newestFirst) {
        return new PayrollPeriodQuery() {
            @Override
            public Optional<String> newestOpenPeriodId(String workspaceId) {
                return newestFirst.stream().filter(p -> p.status() == PeriodStatus.OPEN).map(PeriodRef::id).findFirst();
            }

            @Override
            public Optional<PeriodState> stateOf(String periodId, String workspaceId) {
                return WS.equals(workspaceId)
                        ? newestFirst.stream().filter(p -> p.id().equals(periodId))
                                .map(p -> new PeriodState(p.id(), p.name(), p.status())).findFirst()
                        : Optional.empty();
            }

            @Override
            public List<PeriodRef> listPeriods(String workspaceId) {
                return WS.equals(workspaceId) ? newestFirst : List.of();
            }

            @Override
            public boolean snapshotHolds(String periodId, String taskId) {
                return false;
            }
        };
    }

    private static final PeriodRef LOCKED_NEWEST = new PeriodRef("p-nov", "November 2026", PeriodStatus.LOCKED);
    private static final PeriodRef OPEN_MIDDLE = new PeriodRef("p-oct", "October 2026", PeriodStatus.OPEN);
    private static final PeriodRef OPEN_OLDER = new PeriodRef("p-sep", "September 2026", PeriodStatus.OPEN);
    private static final PeriodRef CLOSED_OLDEST = new PeriodRef("p-aug", "August 2026", PeriodStatus.CLOSED);

    @Test
    void noPeriodIdTakesTheNewestOpenPeriod_evenWhenALockedOneIsNewer() {
        ReportScope scope = port(List.of(LOCKED_NEWEST, OPEN_MIDDLE, OPEN_OLDER, CLOSED_OLDEST)).reportScope(WS, null);

        assertEquals("p-oct", scope.periodId());
        assertEquals("October 2026", scope.periodName());
        assertEquals("OPEN", scope.periodStatusName());
        assertTrue(scope.periodDefaulted());
        assertFalse(scope.wholeWorkspace());
    }

    @Test
    void withNoOpenPeriodTheNewestLockedOrClosedOne() {
        ReportScope scope = port(List.of(LOCKED_NEWEST, CLOSED_OLDEST)).reportScope(WS, "  ");
        assertEquals("p-nov", scope.periodId());
        assertEquals(PeriodStatus.LOCKED, scope.periodStatus());
        assertTrue(scope.periodDefaulted());

        assertEquals("p-aug", port(List.of(CLOSED_OLDEST)).reportScope(WS, "").periodId());
    }

    @Test
    void aWorkspaceWithoutPeriodsReportsTheWholeWorkspace() {
        ReportScope scope = port(List.of()).reportScope(WS, null);

        assertTrue(scope.wholeWorkspace());
        assertNull(scope.periodId());
        assertNull(scope.periodName());
        assertNull(scope.periodStatusName());
        assertTrue(scope.periodDefaulted(), "defaulted: the caller sent nothing and there was nothing to pick");
    }

    @Test
    void allInAnyCaseIsTheWholeWorkspace_notDefaulted() {
        for (String all : List.of("all", "ALL", " All ")) {
            ReportScope scope = port(List.of(OPEN_MIDDLE)).reportScope(WS, all);
            assertTrue(scope.wholeWorkspace(), all);
            assertFalse(scope.periodDefaulted(), all);
        }
    }

    @Test
    void anExplicitPeriodIsUsedWhateverItsStatus() {
        PayrollPeriodQuery port = port(List.of(LOCKED_NEWEST, OPEN_MIDDLE, CLOSED_OLDEST));

        ReportScope closed = port.reportScope(WS, "p-aug");
        assertEquals("p-aug", closed.periodId());
        assertEquals("CLOSED", closed.periodStatusName());
        assertFalse(closed.periodDefaulted());
        assertEquals("p-oct", port.reportScope(WS, " p-oct ").periodId(), "trimmed");
    }

    @Test
    void anUnknownOrForeignPeriodIs1603() {
        PayrollPeriodQuery port = port(List.of(OPEN_MIDDLE));

        AppException unknown = assertThrows(AppException.class, () -> port.reportScope(WS, "no-such-period"));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, unknown.getErrorCode());
        // The same id asked through another workspace: the adapter does not see it there ⇒ the same 1603.
        AppException foreign = assertThrows(AppException.class, () -> port.reportScope("ws-2", "p-oct"));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, foreign.getErrorCode());
    }
}
