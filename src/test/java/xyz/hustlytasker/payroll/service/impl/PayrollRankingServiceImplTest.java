package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodRankingResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Round E (owner decision 2026-10-14) — pure Mockito, {@link PayrollRankingServiceImpl}: the "Monthly rank" of a period —
 * order (base, then tasks, then the Lock's userId tie-break; unique positions), the bonus joined from {@code MonthlyBonus} as
 * stored (never recomputed), totals, the OPEN flag, legacy rows (null base, bonus without a rank row) and the guard order.
 * ke-final review: snapshot editors the old app never ranked, {@code fromOldApp}.
 *
 * <p>Round E2 (owner answers of 2026-10-14): the workspace switch "Count adjustments in the Monthly rank" (off: task pay only;
 * on: + the editor's adjustments, negative ones included, and adjustment-only editors listed), every period — old-app ones
 * too — ordered by money (round E's "old bonus holders first" is gone), ties by tasks then userId, the stored bonus kept on
 * its row whatever its position, the mode flag.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollRankingServiceImplTest {

    private static final String WS = "ws-1";
    private static final String PERIOD_ID = "october";
    private static final String ADMIN = "admin-1";

    @Mock private PayrollAccessGuard accessGuard;
    @Mock private MonthlyRankRepository monthlyRankRepository;
    @Mock private MonthlyBonusRepository monthlyBonusRepository;
    @Mock private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Mock private PayoutCurrencyRepository payoutCurrencyRepository;
    @Mock private UserRepository userRepository;
    @Mock private WorkspaceSettingsService workspaceSettingsService;

    private PayrollRankingServiceImpl service;
    private PayrollPeriod period;

    @BeforeEach
    void setUp() {
        service = new PayrollRankingServiceImpl(accessGuard, monthlyRankRepository, monthlyBonusRepository,
                payrollPeriodItemRepository, payoutCurrencyRepository, userRepository, workspaceSettingsService);
        // The default (V87): adjustments are not counted.
        when(workspaceSettingsService.monthlyRankCountsAdjustments(WS)).thenReturn(false);
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of());
        when(accessGuard.requirePayrollReader(ADMIN, WS))
                .thenReturn(Workspace.builder().id(WS).profileId("profile-1").status(WorkspaceStatus.ACTIVE).build());
        period = PayrollPeriod.builder().id(PERIOD_ID).workspaceId(WS).name("October 2026")
                .status(PayrollPeriodStatus.LOCKED).version(1).build();
        when(accessGuard.loadPeriod(WS, PERIOD_ID)).thenAnswer(inv -> period);
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of());
        when(userRepository.findAllById(anyCollection())).thenReturn(List.of(
                User.builder().id("u-a").username("anh").nickname("Anh").avatarUrl("https://cdn.example/a.png").build(),
                User.builder().id("u-b").username("bao").build(),
                User.builder().id("u-c").username("chi").nickname(" ").build(),
                User.builder().id("u-d").username("dung").build()));
    }

    private static MonthlyRank rank(String userId, String base, Integer tasks, String currency) {
        return MonthlyRank.builder().id("r-" + userId).userId(userId).workspaceId(WS).payrollPeriodId(PERIOD_ID)
                .baseVnd(base != null ? new BigDecimal(base) : null).totalTasks(tasks).payoutCurrency(currency).build();
    }

    private static MonthlyBonus bonus(String userId, int tier, String percent, String amount) {
        return MonthlyBonus.builder().id("b-" + userId).userId(userId).workspaceId(WS).payrollPeriodId(PERIOD_ID).rank(tier)
                .revenue(BigDecimal.ONE).bonusPercent(new BigDecimal(percent)).bonusAmount(new BigDecimal(amount)).build();
    }

    private static MonthlyRank oldAppRank(String userId, String base, Integer tasks) {
        MonthlyRank rank = rank(userId, base, tasks, "VND");
        rank.setIsLocked(true); // the old app wrote isLocked = true; this app's Lock writes false
        return rank;
    }

    /** One editor of {@code sumByAssigneeForPeriod}: TASK pay, ADJUSTMENT pay, TASK count. */
    private record Totals(String assigneeId, BigDecimal taskTotal, BigDecimal adjustmentTotal, Long taskCount)
            implements PayrollPeriodItemRepository.AssigneeItemTotals {
        Totals(String assigneeId, String taskTotal, String adjustmentTotal, long taskCount) {
            this(assigneeId, new BigDecimal(taskTotal), new BigDecimal(adjustmentTotal), Long.valueOf(taskCount));
        }

        @Override public String getAssigneeId() { return assigneeId; }
        @Override public BigDecimal getTaskTotal() { return taskTotal; }
        @Override public BigDecimal getAdjustmentTotal() { return adjustmentTotal; }
        @Override public Long getTaskCount() { return taskCount; }
    }

    private static List<String> order(PayrollPeriodRankingResponse response) {
        return response.getRows().stream().map(PayrollPeriodRankingResponse.Row::getUserId).toList();
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertAmount(expected, actual, "");
    }

    private static void assertAmount(String expected, BigDecimal actual, String why) {
        assertNotNull(actual);
        assertEquals(0, new BigDecimal(expected).compareTo(actual), why + " expected " + expected + " but was " + actual);
    }

    // ------------------------------------------------------------------------------------------------------------ order

    @Test
    void order_isBaseDesc_thenTasksDesc_thenUserId_positionsUnique() {
        // u-b and u-a tie on base: more tasks first. u-d and u-c tie on base AND tasks: the Lock's tie-break (userId asc).
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-d", "500000", 1, "VND"),
                rank("u-a", "2000000", 2, "VND"),
                rank("u-c", "500000", 1, "USD"),
                rank("u-b", "2000000", 3, "VND")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);

        assertTrue(response.getRankingAvailable());
        assertEquals(List.of("u-b", "u-a", "u-c", "u-d"), order(response));
        assertEquals(List.of(1, 2, 3, 4), response.getRows().stream().map(PayrollPeriodRankingResponse.Row::getPosition).toList());
        assertEquals(PERIOD_ID, response.getPeriod().getId());
        assertEquals("LOCKED", response.getPeriod().getStatus());
    }

    @Test
    void names_areTheSalaryPagesDisplayName_withAvatar_andPayoutCurrency() {
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", "300", 1, null), rank("u-c", "200", 1, "USD"), rank("u-gone", "100", 1, "VND")));

        List<PayrollPeriodRankingResponse.Row> rows = service.getRanking(ADMIN, WS, PERIOD_ID).getRows();

        assertEquals("Anh", rows.get(0).getDisplayName());
        assertEquals("anh", rows.get(0).getUsername());
        assertEquals("https://cdn.example/a.png", rows.get(0).getAvatarUrl());
        assertEquals("VND", rows.get(0).getPayoutCurrency(), "no currency on the row = dong (V65)");
        assertEquals("chi", rows.get(1).getDisplayName(), "a blank nickname falls back to the username");
        assertEquals("USD", rows.get(1).getPayoutCurrency());
        assertEquals("", rows.get(2).getDisplayName(), "a user that is gone has no name");
        assertNull(rows.get(2).getAvatarUrl());
    }

    // ------------------------------------------------------------------------------------------------------------ bonus

    @Test
    void bonus_isTheStoredMonthlyBonus_totalIsBasePlusBonus_totalsAddUp() {
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", "1500000.000000000000000000000000000000", 2, "VND"),
                rank("u-b", "1500000", 1, "VND"),
                rank("u-c", "800000", 1, "VND")));
        // Stored amounts are shown as they are — 150001 is not 10 % of 1 500 000, and is still what the Salary page pays.
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-a", 1, "10.000", "150001"), bonus("u-b", 2, "5", "75000")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);
        List<PayrollPeriodRankingResponse.Row> rows = response.getRows();

        assertEquals(List.of("u-a", "u-b", "u-c"), order(response));
        assertEquals(1, rows.get(0).getBonus().getRank());
        assertEquals("10", rows.get(0).getBonus().getPercent().toPlainString());
        assertAmount("150001", rows.get(0).getBonus().getAmount());
        assertEquals("1500000", rows.get(0).getBaseVnd().toPlainString(), "trailing zeros stripped");
        assertAmount("1650001", rows.get(0).getTotal());
        assertEquals(2, rows.get(1).getBonus().getRank());
        assertAmount("1575000", rows.get(1).getTotal());
        assertNull(rows.get(2).getBonus());
        assertAmount("0", rows.get(2).getBonusAmount());
        assertAmount("800000", rows.get(2).getTotal());

        assertEquals(3, response.getTotals().getEditorCount());
        assertAmount("3800000", response.getTotals().getBase());
        assertAmount("225001", response.getTotals().getBonus());
        assertAmount("4025001", response.getTotals().getTotal());
    }

    @Test
    void legacy_nullBaseCountsAsZero_andABonusWithoutARankRowStillGetsARow() {
        period.setLegacyMonth(5);
        period.setLegacyYear(2026);
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", null, null, null), rank("u-b", "100", 4, "VND")));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-d", 1, "10", "50000")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);
        List<PayrollPeriodRankingResponse.Row> rows = response.getRows();

        assertEquals(List.of("u-b", "u-a", "u-d"), order(response));
        assertAmount("0", rows.get(1).getBaseVnd());
        assertEquals(0, rows.get(1).getTotalTasks());
        assertEquals(1, rows.get(2).getBonus().getRank());
        assertAmount("50000", rows.get(2).getTotal());
        assertEquals(5, response.getPeriod().getLegacyMonth());
    }

    // ---------------------------------------------------------------------------------------- old app (ke-final review)

    @Test
    void newAppLock_isNotFromTheOldApp_andTheSnapshotAddsNobodyTheRanksAlreadyHold() {
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", "300", 2, "VND"), rank("u-b", "200", 1, "VND")));
        // The same editors as the snapshot (a Lock of this app writes exactly these); u-c has an adjustment only.
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-a", "999", "0", 2), new Totals("u-b", "200", "50", 1), new Totals("u-c", "0", "70", 0)));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);

        assertFalse(response.getFromOldApp());
        assertEquals(List.of("u-a", "u-b"), order(response), "switch off: an adjustment-only editor is not ranked");
        assertAmount("300", response.getRows().get(0).getBaseVnd(), "the rank row wins over the snapshot sum");
        verify(payoutCurrencyRepository, never()).findByWorkspaceId(any());
    }

    @Test
    void legacyPeriodNeverRanked_listsTheRebuiltSnapshotsEditors_likeTheSalaryPage() {
        // V80 locked this cycle because of a payment; the old app never ranked it (no MonthlyRank row) — V82 rebuilt the
        // snapshot, so the Salary page pays u-a, u-b and u-c.
        period.setLegacyMonth(7);
        period.setLegacyYear(2026);
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of());
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-c", "400000", "0", 1), new Totals("u-a", "900000", "25000", 3),
                new Totals("u-b", "900000", "0", 2)));
        when(payrollPeriodItemRepository.existsByWorkspaceIdAndPayrollPeriodIdAndKindAndReconstructedTrue(WS, PERIOD_ID,
                PayrollPeriodItemKind.TASK)).thenReturn(true);
        when(payoutCurrencyRepository.findByWorkspaceId(WS)).thenReturn(List.of(
                PayoutCurrency.builder().workspaceId(WS).userId("u-b").currency("USD").build()));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);
        List<PayrollPeriodRankingResponse.Row> rows = response.getRows();

        assertTrue(response.getRankingAvailable());
        assertTrue(response.getFromOldApp(), "a rebuilt (reconstructed) snapshot = locked in the old app");
        assertEquals(List.of("u-a", "u-b", "u-c"), order(response));
        assertAmount("900000", rows.get(0).getBaseVnd(), "TASK pay only: adjustments are not counted by default");
        assertNull(rows.get(0).getAdjustmentsVnd(), "switch off: no adjustments on the row");
        assertAmount("900000", rows.get(0).getRankValueVnd());
        assertFalse(response.getAdjustmentsCounted());
        assertNull(response.getTotals().getAdjustments());
        assertEquals(3, rows.get(0).getTotalTasks());
        assertEquals("VND", rows.get(0).getPayoutCurrency());
        assertEquals("USD", rows.get(1).getPayoutCurrency(), "the member's payout currency, as V82 sets it");
        assertEquals(3, response.getTotals().getEditorCount());
        assertAmount("2200000", response.getTotals().getBase());
    }

    @Test
    void oldAppRanks_coverOnlySomeEditors_theOthersComeFromTheSnapshot_andABonusHolderKeepsItsSnapshotBase() {
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                oldAppRank("u-b", "500000", 9)));
        // u-a (an ADMIN-role editor the old ranking skipped) and u-d (bonus holder whose rank row is gone) are in the snapshot.
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-b", "777", "0", 4), new Totals("u-a", "300000", "0", 2), new Totals("u-d", "800000", "0", 5)));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-d", 1, "10", "80000")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);
        List<PayrollPeriodRankingResponse.Row> rows = response.getRows();

        assertTrue(response.getFromOldApp(), "a rank row the old app wrote (isLocked = true)");
        assertEquals(List.of("u-d", "u-b", "u-a"), order(response));
        assertAmount("800000", rows.get(0).getBaseVnd(), "not 0: the snapshot holds the bonus holder's base");
        assertEquals(5, rows.get(0).getTotalTasks());
        assertAmount("880000", rows.get(0).getTotal());
        assertAmount("500000", rows.get(1).getBaseVnd(), "an old rank row is shown as stored");
        assertEquals(9, rows.get(1).getTotalTasks());
        assertAmount("300000", rows.get(2).getBaseVnd());
    }

    @Test
    void oldApp_isRankedByMoneyLikeEveryPeriod_andKeepsItsStoredBonusOnTheRow() {
        // Round E2 (owner Q2): the old app gave tier 1 to u-b and tier 2 to u-a (its revenue at its lock time); the stored
        // bases put u-a, then u-c, ahead of u-b. Whoever got the most money stands first; the stored tiers stay on their rows.
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                oldAppRank("u-a", "2000000", 6), oldAppRank("u-b", "1500000", 8), oldAppRank("u-c", "1800000", 3),
                oldAppRank("u-d", "100000", 1)));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-b", 1, "15", "225000"), bonus("u-a", 2, "10", "200000")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);
        List<PayrollPeriodRankingResponse.Row> rows = response.getRows();

        assertTrue(response.getFromOldApp());
        assertEquals(List.of("u-a", "u-c", "u-b", "u-d"), order(response));
        assertEquals(List.of(1, 2, 3, 4), rows.stream().map(PayrollPeriodRankingResponse.Row::getPosition).toList());
        assertEquals(2, rows.get(0).getBonus().getRank(), "position 1 keeps the tier the old app gave it");
        assertAmount("200000", rows.get(0).getBonusAmount());
        assertAmount("2200000", rows.get(0).getTotal());
        assertNull(rows.get(1).getBonus());
        assertEquals(1, rows.get(2).getBonus().getRank(), "the old tier 1 sits at position 3, as stored");
        assertAmount("225000", rows.get(2).getBonus().getAmount());
        assertAmount("1725000", rows.get(2).getTotal());
        verify(monthlyBonusRepository, never()).save(any());
    }

    @Test
    void oldApp_withAdjustmentsCounted_ranksByMoneyPlusAdjustmentsToo_andKeepsTheOldBonus() {
        when(workspaceSettingsService.monthlyRankCountsAdjustments(WS)).thenReturn(true);
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                oldAppRank("u-a", "1000000", 3), oldAppRank("u-b", "900000", 2)));
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-a", "1000000", "0", 3), new Totals("u-b", "900000", "300000", 2)));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-a", 1, "10", "100000")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);

        assertTrue(response.getFromOldApp());
        assertEquals(List.of("u-b", "u-a"), order(response), "900 000 + 300 000 is more than 1 000 000");
        assertEquals(1, response.getRows().get(1).getBonus().getRank());
        assertAmount("1100000", response.getRows().get(1).getTotal());
    }

    @Test
    void newAppLock_keepsTheLocksOrder_aDisabledTierOneDoesNotMoveTierTwoUp() {
        // This app's Lock: tier 1 off, tier 2 on — position 1 has no bonus, position 2 has "Rank 2". Same order as the Lock.
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", "2000000", 2, "VND"), rank("u-b", "1500000", 1, "VND")));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-b", 2, "5", "75000")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);

        assertFalse(response.getFromOldApp());
        assertEquals(List.of("u-a", "u-b"), order(response));
        assertNull(response.getRows().get(0).getBonus());
        assertEquals(2, response.getRows().get(1).getBonus().getRank());
    }

    // ------------------------------------------------------------------------------- round E2: adjustments switch, ties

    @Test
    void switchOff_ranksByTaskPayOnly_positionNIsBonusTierN_adjustmentsAreNull() {
        // The default: u-b's +900 000 adjustment and u-c's adjustment-only row change nothing — the Lock's order and tiers.
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", "2000000", 2, "VND"), rank("u-b", "1500000", 1, "VND")));
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-a", "2000000", "-50000", 2), new Totals("u-b", "1500000", "900000", 1),
                new Totals("u-c", "0", "70000", 0)));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-a", 1, "10", "200000"), bonus("u-b", 2, "5", "75000")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);
        List<PayrollPeriodRankingResponse.Row> rows = response.getRows();

        assertFalse(response.getAdjustmentsCounted());
        assertEquals(List.of("u-a", "u-b"), order(response));
        assertEquals(1, rows.get(0).getBonus().getRank());
        assertEquals(2, rows.get(1).getBonus().getRank());
        for (PayrollPeriodRankingResponse.Row row : rows) {
            assertNull(row.getAdjustmentsVnd());
            assertEquals(0, row.getBaseVnd().compareTo(row.getRankValueVnd()));
        }
        assertAmount("2200000", rows.get(0).getTotal());
        assertAmount("1575000", rows.get(1).getTotal());
        assertNull(response.getTotals().getAdjustments());
        assertAmount("3775000", response.getTotals().getTotal());
        verify(payoutCurrencyRepository, never()).findByWorkspaceId(any());
    }

    @Test
    void switchOn_addsEachEditorsAdjustments_negativeOnesMoveAnEditorDown_andAdjustmentOnlyEditorsAreListed() {
        when(workspaceSettingsService.monthlyRankCountsAdjustments(WS)).thenReturn(true);
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", "300000", 2, "VND"), rank("u-b", "200000", 1, "VND")));
        // u-a: 300 000 - 150 000 = 150 000; u-b: 200 000 + 50 000 = 250 000; u-c: adjustment only, +70 000; u-d: -20 000 only.
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-a", "300000", "-150000", 2), new Totals("u-b", "200000", "50000", 1),
                new Totals("u-c", "0", "70000", 0), new Totals("u-d", "0", "-20000", 0)));
        when(payoutCurrencyRepository.findByWorkspaceId(WS)).thenReturn(List.of(
                PayoutCurrency.builder().workspaceId(WS).userId("u-c").currency("USD").build()));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-a", 1, "10", "30000")));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);
        List<PayrollPeriodRankingResponse.Row> rows = response.getRows();

        assertTrue(response.getAdjustmentsCounted());
        assertFalse(response.getFromOldApp());
        assertEquals(List.of("u-b", "u-a", "u-c", "u-d"), order(response));
        assertEquals(List.of(1, 2, 3, 4), rows.stream().map(PayrollPeriodRankingResponse.Row::getPosition).toList());

        assertAmount("200000", rows.get(0).getBaseVnd());
        assertAmount("50000", rows.get(0).getAdjustmentsVnd());
        assertAmount("250000", rows.get(0).getRankValueVnd());
        assertAmount("250000", rows.get(0).getTotal());
        assertNull(rows.get(0).getBonus());

        assertAmount("-150000", rows.get(1).getAdjustmentsVnd());
        assertAmount("150000", rows.get(1).getRankValueVnd());
        assertEquals(1, rows.get(1).getBonus().getRank(), "the bonus given at Lock stays, whatever the position");
        assertAmount("30000", rows.get(1).getBonusAmount());
        assertAmount("180000", rows.get(1).getTotal(), "base + adjustments + bonus");

        assertEquals(0, rows.get(2).getTotalTasks(), "an editor with adjustments only is listed with 0 tasks");
        assertAmount("0", rows.get(2).getBaseVnd());
        assertAmount("70000", rows.get(2).getAdjustmentsVnd());
        assertAmount("70000", rows.get(2).getTotal());
        assertEquals("USD", rows.get(2).getPayoutCurrency());
        assertAmount("-20000", rows.get(3).getRankValueVnd());
        assertAmount("-20000", rows.get(3).getTotal());
        assertEquals("VND", rows.get(3).getPayoutCurrency());

        assertEquals(4, response.getTotals().getEditorCount());
        assertAmount("500000", response.getTotals().getBase());
        assertAmount("-50000", response.getTotals().getAdjustments());
        assertAmount("30000", response.getTotals().getBonus());
        assertAmount("480000", response.getTotals().getTotal());
    }

    @Test
    void switchOn_aRankedEditorWithoutAdjustmentsShowsZero_notNull() {
        when(workspaceSettingsService.monthlyRankCountsAdjustments(WS)).thenReturn(true);
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", "300000", 2, "VND")));
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-a", "300000", "0", 2)));

        PayrollPeriodRankingResponse.Row row = service.getRanking(ADMIN, WS, PERIOD_ID).getRows().get(0);

        assertAmount("0", row.getAdjustmentsVnd());
        assertAmount("300000", row.getTotal());
    }

    @Test
    void ties_onValue_moreTasksFirst_thenTheBonusCalculationsUserIdOrder() {
        when(workspaceSettingsService.monthlyRankCountsAdjustments(WS)).thenReturn(true);
        // Every value is 200 000: u-a 100 000 + 100 000 with 1 task; u-c 150 000 + 50 000 and u-b 200 000, both 2 tasks.
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-c", "150000", 2, "VND"), rank("u-a", "100000", 1, "VND"), rank("u-b", "200000", 2, "VND")));
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-a", "100000", "100000", 1), new Totals("u-c", "150000", "50000", 2),
                new Totals("u-b", "200000", "0", 2)));

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);

        assertEquals(List.of("u-b", "u-c", "u-a"), order(response));
        assertEquals(List.of(1, 2, 3), response.getRows().stream().map(PayrollPeriodRankingResponse.Row::getPosition).toList());
    }

    @Test
    void switchOn_aBonusHolderOvertakenByAdjustments_keepsItsTier_positionsStayUnique() {
        when(workspaceSettingsService.monthlyRankCountsAdjustments(WS)).thenReturn(true);
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of(
                rank("u-a", "2000000", 2, "VND"), rank("u-b", "1500000", 1, "VND")));
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-a", "2000000", "0", 2), new Totals("u-b", "1500000", "1000000", 1)));
        when(monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(WS, PERIOD_ID)).thenReturn(List.of(
                bonus("u-a", 1, "10", "200000"), bonus("u-b", 2, "5", "75000")));

        List<PayrollPeriodRankingResponse.Row> rows = service.getRanking(ADMIN, WS, PERIOD_ID).getRows();

        assertEquals("u-b", rows.get(0).getUserId());
        assertEquals(2, rows.get(0).getBonus().getRank(), "tier 2 as given at Lock, now at position 1");
        assertAmount("75000", rows.get(0).getBonusAmount(), "never recomputed on the new value");
        assertAmount("2575000", rows.get(0).getTotal());
        assertEquals(1, rows.get(1).getBonus().getRank());
        assertEquals(List.of(1, 2), rows.stream().map(PayrollPeriodRankingResponse.Row::getPosition).toList());
    }

    // ------------------------------------------------------------------------------------------------------- statuses

    @Test
    void openPeriod_hasNoRows_andSaysTheRankingComesAtLock_withoutReadingRanks() {
        period.setStatus(PayrollPeriodStatus.OPEN);

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);

        assertFalse(response.getRankingAvailable());
        assertFalse(response.getFromOldApp());
        assertFalse(response.getAdjustmentsCounted());
        assertTrue(response.getRows().isEmpty());
        assertEquals(0, response.getTotals().getEditorCount());
        assertAmount("0", response.getTotals().getTotal());
        assertEquals("OPEN", response.getPeriod().getStatus());
        verifyNoInteractions(monthlyRankRepository, monthlyBonusRepository, payrollPeriodItemRepository, userRepository);
    }

    @Test
    void openPeriod_withTheSwitchOn_stillHasNoRows_butSaysTheMode() {
        when(workspaceSettingsService.monthlyRankCountsAdjustments(WS)).thenReturn(true);
        period.setStatus(PayrollPeriodStatus.OPEN);

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);

        assertFalse(response.getRankingAvailable());
        assertTrue(response.getAdjustmentsCounted());
        assertTrue(response.getRows().isEmpty());
        assertAmount("0", response.getTotals().getAdjustments());
        verifyNoInteractions(monthlyRankRepository, monthlyBonusRepository, payrollPeriodItemRepository, userRepository);
    }

    @Test
    void lockedPeriodWithAdjustmentsOnly_hasNobodyToRankWhenOff_andListsThemWhenOn() {
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of());
        when(payrollPeriodItemRepository.sumByAssigneeForPeriod(WS, PERIOD_ID)).thenReturn(List.of(
                new Totals("u-a", "0", "40000", 0)));

        assertTrue(service.getRanking(ADMIN, WS, PERIOD_ID).getRows().isEmpty());

        when(workspaceSettingsService.monthlyRankCountsAdjustments(WS)).thenReturn(true);
        PayrollPeriodRankingResponse on = service.getRanking(ADMIN, WS, PERIOD_ID);
        assertEquals(List.of("u-a"), order(on));
        assertAmount("40000", on.getRows().get(0).getTotal());
    }

    @Test
    void closedPeriod_isReadable_andALockWithoutRanksIsAvailableButEmpty() {
        period.setStatus(PayrollPeriodStatus.CLOSED);
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of());

        PayrollPeriodRankingResponse response = service.getRanking(ADMIN, WS, PERIOD_ID);

        assertTrue(response.getRankingAvailable());
        assertTrue(response.getRows().isEmpty());
        verifyNoInteractions(userRepository);
    }

    // ---------------------------------------------------------------------------------------------------------- guard

    @Test
    void guard_refusalsPropagate_beforeAnyRead() {
        when(accessGuard.requirePayrollReader("stranger", WS)).thenThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        AppException denied = assertThrows(AppException.class, () -> service.getRanking("stranger", WS, PERIOD_ID));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, denied.getErrorCode());
        verifyNoInteractions(monthlyRankRepository, workspaceSettingsService);

        when(accessGuard.loadPeriod(WS, "foreign")).thenThrow(new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));
        AppException missing = assertThrows(AppException.class, () -> service.getRanking(ADMIN, WS, "foreign"));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, missing.getErrorCode());
        verifyNoInteractions(monthlyRankRepository);
    }

    @Test
    void guard_runsBeforeAnyRead_inTheSalaryPagesOrder() {
        when(monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID)).thenReturn(List.of());
        service.getRanking(ADMIN, WS, PERIOD_ID);
        InOrder inOrder = inOrder(accessGuard, workspaceSettingsService, monthlyRankRepository);
        inOrder.verify(accessGuard).requirePayrollReader(ADMIN, WS);
        inOrder.verify(accessGuard).loadPeriod(WS, PERIOD_ID);
        inOrder.verify(workspaceSettingsService).monthlyRankCountsAdjustments(WS);
        inOrder.verify(monthlyRankRepository).findByWorkspaceIdAndPayrollPeriodId(WS, PERIOD_ID);
    }
}
