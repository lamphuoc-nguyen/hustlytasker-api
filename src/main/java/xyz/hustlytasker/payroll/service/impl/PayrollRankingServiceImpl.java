package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodRankingResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.service.PayrollRankingService;
import xyz.hustlytasker.payroll.util.BonusTierRanking;
import xyz.hustlytasker.payroll.util.PayoutMoney;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static xyz.hustlytasker.payroll.util.PayrollAmounts.clean;
import static xyz.hustlytasker.payroll.util.PayrollAmounts.orZero;

/**
 * Round E (owner decision 2026-10-14) — the "Monthly rank" of a payroll period: the {@code MonthlyRank} rows the Lock wrote
 * (one per snapshot editor: base, task count, payout currency), joined with the period's {@code MonthlyBonus} rows — the
 * source the Salary page reads for a locked period, so the bonus is the same figure there.
 *
 * <p><b>Round E2 (owner answers of 2026-10-14, BAO-CAO-KY-LUONG §8 new questions 1-3).</b>
 * <ul>
 *   <li><b>Adjustments</b> (Q1): not counted by default; the workspace setting
 *       {@code WorkspaceSettings.monthlyRankCountsAdjustments} ("Count adjustments in the Monthly rank", Agency settings ›
 *       General › Payroll) turns them on. Off: an editor's value is their base (TASK pay of the snapshot). On: base + the sum of
 *       their ADJUSTMENT items of the period (positive or negative), and editors who have only adjustments in the period are
 *       listed too (0 tasks). Read at every request, so the switch changes how every period is shown — never a bonus.</li>
 *   <li><b>Order</b> (Q2), for EVERY period, old-app ones included: value desc. Round E's "old-app bonus holders first in
 *       their stored tier order" is gone — whoever received the most money in the period stands first.</li>
 *   <li><b>Ties</b> (Q3, decided by the team): more completed tasks first, then the fixed order the bonus calculation uses
 *       ({@code userId}) — {@link BonusTierRanking#ORDER} on (userId, value, tasks). With the switch off, in a period locked
 *       by this app, position n is therefore the editor the Lock gave tier n. Positions are unique, 1..n.</li>
 *   <li><b>Bonus</b>: always the one given at Lock ({@code MonthlyBonus}, never recomputed; old-app periods: the stored old
 *       bonus). Its tier can differ from the position (switch on, or an old-app period whose old app ranked by its own
 *       figures); the web says so once under the table. {@code total} = base + counted adjustments + bonus.</li>
 * </ul>
 *
 * <p><b>Legacy (round E, ke-final review).</b> Periods V80 made from the old app's cycles carry the old {@code MonthlyRank} /
 * {@code MonthlyBonus} rows (V81 linked them, V82 filled base and payout currency of the LOCKED ones); they are shown as
 * stored. Those rows do not cover every editor the Salary page pays: the old app ranked only some roles, its "Revert bonus"
 * deleted the ranks, and a cycle V80 locked because of a payment was often never ranked — while V82 rebuilt a full snapshot
 * for every legacy LOCKED period. So every editor with a TASK item in the period's snapshot and no rank row gets a row from
 * the snapshot (base = their TASK items, tasks = their count, payout currency as V82 sets it); a bonus holder with neither
 * gets base 0, so no bonus money is hidden. A Lock of this app writes a rank row for exactly its snapshot editors, so this
 * adds nothing there. {@code fromOldApp} = a rank row the old app wrote ({@code isLocked = true}; this app writes false) or
 * a rebuilt ({@code reconstructed}) snapshot item; since E2 it no longer changes the order, only the web's wording.
 *
 * <p><b>OPEN.</b> Nothing is read: the ranking is taken at Lock ({@code rankingAvailable = false}), whatever the switch.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PayrollRankingServiceImpl implements PayrollRankingService {

    private final PayrollAccessGuard accessGuard;
    private final MonthlyRankRepository monthlyRankRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;
    private final PayoutCurrencyRepository payoutCurrencyRepository;
    private final UserRepository userRepository;
    /** The workspace's "Count adjustments in the Monthly rank" switch (tenant::service — an existing edge of payroll). */
    private final WorkspaceSettingsService workspaceSettingsService;

    @Override
    public PayrollPeriodRankingResponse getRanking(String callerUserId, String workspaceId, String periodId) {
        // The Salary page's read rule, in its order: access (generic 1103), then the period (1603 unknown or foreign).
        accessGuard.requirePayrollReader(callerUserId, workspaceId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        boolean countAdjustments = workspaceSettingsService.monthlyRankCountsAdjustments(workspaceId);
        if (!period.getStatus().isLockedOrClosed()) {
            return response(period, false, false, countAdjustments, List.of());
        }

        Map<String, Entry> entries = new LinkedHashMap<>();
        boolean oldAppRanks = false;
        for (MonthlyRank rank : monthlyRankRepository.findByWorkspaceIdAndPayrollPeriodId(workspaceId, periodId)) {
            if (rank.getUserId() != null) {
                oldAppRanks |= Boolean.TRUE.equals(rank.getIsLocked());
                entries.putIfAbsent(rank.getUserId(), new Entry(rank.getUserId(), orZero(rank.getBaseVnd()),
                        rank.getTotalTasks() != null ? rank.getTotalTasks() : 0, rank.getPayoutCurrency()));
            }
        }
        // One pass over the period's items: each editor's adjustments (kept only when the switch is on); snapshot editors
        // without a rank row (legacy periods only — see the class doc) with base and tasks from the snapshot; and, with the
        // switch on, editors who have only adjustments (base 0, 0 tasks).
        Map<String, BigDecimal> adjustments = new HashMap<>();
        Map<String, String> payoutCurrencies = null;
        for (PayrollPeriodItemRepository.AssigneeItemTotals totals
                : payrollPeriodItemRepository.sumByAssigneeForPeriod(workspaceId, periodId)) {
            String assigneeId = totals.getAssigneeId();
            if (assigneeId == null) {
                continue;
            }
            long taskCount = totals.getTaskCount() != null ? totals.getTaskCount() : 0L;
            if (countAdjustments) {
                adjustments.merge(assigneeId, orZero(totals.getAdjustmentTotal()), BigDecimal::add);
            }
            if (entries.containsKey(assigneeId) || (taskCount <= 0 && !countAdjustments)) {
                continue;
            }
            if (payoutCurrencies == null) {
                payoutCurrencies = payoutCurrencyRepository.findByWorkspaceId(workspaceId).stream()
                        .collect(Collectors.toMap(PayoutCurrency::getUserId, PayoutCurrency::getCurrency, (a, b) -> a));
            }
            entries.put(assigneeId, new Entry(assigneeId, taskCount > 0 ? orZero(totals.getTaskTotal()) : BigDecimal.ZERO,
                    (int) taskCount, payoutCurrencies.get(assigneeId)));
        }
        Map<String, MonthlyBonus> bonuses = new LinkedHashMap<>();
        for (MonthlyBonus bonus : monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(workspaceId,
                periodId)) {
            if (bonus.getUserId() != null) {
                bonuses.putIfAbsent(bonus.getUserId(), bonus);
                entries.putIfAbsent(bonus.getUserId(), new Entry(bonus.getUserId(), BigDecimal.ZERO, 0, null));
            }
        }
        boolean fromOldApp = oldAppRanks || payrollPeriodItemRepository
                .existsByWorkspaceIdAndPayrollPeriodIdAndKindAndReconstructedTrue(workspaceId, periodId,
                        PayrollPeriodItemKind.TASK);

        // Q2 + Q3: every period by value desc, then tasks desc, then the bonus calculation's userId order.
        List<BonusTierRanking.EditorBase> ordered = BonusTierRanking.rank(entries.values().stream()
                .map(e -> new BonusTierRanking.EditorBase(e.userId(),
                        e.base().add(countedAdjustments(adjustments, e.userId(), countAdjustments)), e.tasks()))
                .toList());
        Map<String, User> users = entries.isEmpty() ? Map.of() : userRepository.findAllById(entries.keySet()).stream()
                .collect(Collectors.toMap(User::getId, Function.identity(), (a, b) -> a));

        List<PayrollPeriodRankingResponse.Row> rows = new ArrayList<>(ordered.size());
        for (BonusTierRanking.EditorBase editor : ordered) {
            Entry entry = entries.get(editor.userId());
            BigDecimal adjustment = countAdjustments ? countedAdjustments(adjustments, entry.userId(), true) : null;
            rows.add(row(rows.size() + 1, entry, adjustment, bonuses.get(entry.userId()), users.get(entry.userId())));
        }
        return response(period, true, fromOldApp, countAdjustments, rows);
    }

    /** The editor's adjustments of the period when they are counted, else 0. */
    private static BigDecimal countedAdjustments(Map<String, BigDecimal> adjustments, String userId,
                                                 boolean countAdjustments) {
        return countAdjustments ? adjustments.getOrDefault(userId, BigDecimal.ZERO) : BigDecimal.ZERO;
    }

    /** {@code adjustment} is null when adjustments are not counted (the switch is off). */
    private static PayrollPeriodRankingResponse.Row row(int position, Entry entry, BigDecimal adjustment, MonthlyBonus bonus,
                                                        User user) {
        BigDecimal bonusAmount = bonus != null ? orZero(bonus.getBonusAmount()) : BigDecimal.ZERO;
        BigDecimal value = entry.base().add(orZero(adjustment));
        String username = user != null ? user.getUsername() : null;
        String nickname = user != null ? user.getNickname() : null;
        return PayrollPeriodRankingResponse.Row.builder()
                .position(position)
                .userId(entry.userId())
                .username(username)
                .nickname(nickname)
                .displayName(PayrollQueryServiceImpl.displayName(nickname, username))
                .avatarUrl(user != null ? user.getAvatarUrl() : null)
                .totalTasks(entry.tasks())
                .baseVnd(clean(entry.base()))
                .adjustmentsVnd(clean(adjustment))
                .rankValueVnd(clean(value))
                .payoutCurrency(PayoutMoney.currencyOf(entry.payoutCurrency()).name())
                .bonus(bonus != null ? PayrollPeriodRankingResponse.Bonus.builder()
                        .rank(bonus.getRank())
                        .percent(clean(bonus.getBonusPercent()))
                        .amount(clean(bonusAmount))
                        .build() : null)
                .bonusAmount(clean(bonusAmount))
                .total(clean(value.add(bonusAmount)))
                .build();
    }

    private static PayrollPeriodRankingResponse response(PayrollPeriod period, boolean available, boolean fromOldApp,
                                                         boolean countAdjustments,
                                                         List<PayrollPeriodRankingResponse.Row> rows) {
        BigDecimal base = BigDecimal.ZERO;
        BigDecimal adjustments = BigDecimal.ZERO;
        BigDecimal bonus = BigDecimal.ZERO;
        for (PayrollPeriodRankingResponse.Row row : rows) {
            base = base.add(row.getBaseVnd());
            adjustments = adjustments.add(orZero(row.getAdjustmentsVnd()));
            bonus = bonus.add(row.getBonusAmount());
        }
        return PayrollPeriodRankingResponse.builder()
                .period(PayrollQueryServiceImpl.periodInfo(period))
                .rankingAvailable(available)
                .fromOldApp(fromOldApp)
                .adjustmentsCounted(countAdjustments)
                .totals(PayrollPeriodRankingResponse.Totals.builder()
                        .editorCount(rows.size())
                        .base(clean(base))
                        .adjustments(countAdjustments ? clean(adjustments) : null)
                        .bonus(clean(bonus))
                        .total(clean(base.add(adjustments).add(bonus)))
                        .build())
                .rows(rows)
                .build();
    }

    /** One ranked editor while the response is assembled. */
    private record Entry(String userId, BigDecimal base, int tasks, String payoutCurrency) {
    }
}
