package xyz.hustlytasker.payroll.service.impl;

import xyz.hustlytasker.billing.service.EntitlementsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.response.MonthlyBonusResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollLockStatusResponse;
import xyz.hustlytasker.payroll.entity.BonusConfig;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.rank.RankGrader;
import xyz.hustlytasker.payroll.repository.BonusConfigRepository;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
import xyz.hustlytasker.payroll.util.PayrollCycleResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cluster 2 (msg#8-29, calculate) + Cluster 5 (msg#48-54, revert).
 *
 * <p><b>Divergence from the diagram's transaction shape, recorded here per this checklist's own rule of
 * writing down every real deviation:</b> {@link #calculate} is ONE {@code @Transactional} Spring method
 * covering both the msg#14 fast pre-check and the msg#21-26 advisory-locked section, rather than two
 * separate DB transactions. This is functionally equivalent to the diagram's shape: {@code
 * pg_advisory_xact_lock} is scoped to whichever transaction is active when it's acquired regardless of
 * when in that transaction the call happens, and nothing is WRITTEN before the lock is taken — so the
 * two-layer race defence (fast pre-check, then the authoritative re-check at msg#22) still holds exactly
 * as designed. Splitting this into two real Spring transactions would need a self-injected proxy (Spring
 * can't intercept same-class method calls) for no correctness benefit.
 *
 * <p><b>Interpretive calls this document's diagrams/checklist do not pin down (recorded for review):</b>
 * (1) {@code MonthlyRank.totalTasks} is the COUNT of {@code SALARY_COMPLETED} tasks only, not
 * completed+pending — matches the "cycle close-out" framing (grading finished work). (2)
 * {@code MonthlyRank} rows are created for the UNION of editors with completed-task revenue or with
 * penalty rows, not for the full {@code WorkspaceMember} roster — an editor with zero activity this
 * cycle gets no rank row, not a zero row. (3) Missing {@code BonusConfig} (D9's "common case") means
 * zero {@code MonthlyBonus} rows are created, NOT that {@code calculate} fails — locking a cycle must
 * not depend on bonus config existing.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayrollBonusServiceImpl implements PayrollBonusService {

    private final WorkspaceAccessService workspaceAccessService;
    private final PayrollCycleResolver payrollCycleResolver;
    private final TaskRepository taskRepository;
    private final ErrorLogRepository errorLogRepository;
    private final BonusConfigRepository bonusConfigRepository;
    private final MonthlyRankRepository monthlyRankRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayrollLockRepository payrollLockRepository;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final EntitlementsService entitlementsService;
    private final ProfileAccessService profileAccessService;
    private final PayrollRepository payrollRepository;

    @Override
    @Transactional
    public List<MonthlyBonusResponse> calculate(String callerUserId, String workspaceId) {
        // msg#10-12
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        // msg#13
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): tính thưởng + khoá kỳ là ghi bảng lương — cùng trục Profile ADMIN với đường đọc bảng lương.
        profileAccessService.verifyAccess(callerUserId, workspace.getProfileId(), ProfileRole.ADMIN);
        // F17 E: tính lương đủ theo kỳ = PAYROLL_FULL (mọi gói trả phí; GRACE/LOCKED không được chốt lương).
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "PAYROLL_FULL");
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        // msg#14-15: fast pre-check.
        payrollLockRepository.findByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId)
                .filter(lock -> Boolean.TRUE.equals(lock.getIsLocked()))
                .ifPresent(lock -> {
                    throw new AppException(ErrorCode.PAYROLL_CYCLE_LOCKED);
                });

        // Payments are only recordable in a LOCKED cycle, so payment rows in an open cycle predate that rule.
        // Locking over them would leave PAID rows whose bonus disagrees with the one about to be calculated.
        if (payrollRepository.existsByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year())) {
            throw new AppException(ErrorCode.PAYROLL_HAS_PAYMENTS);
        }

        // msg#16-18: three aggregates.
        Map<String, TaskRepository.AssigneeRevenueProjection> completed = toMap(
                taskRepository.sumValueByAssigneeIdForStatuses(workspaceId, TaskStatusCatalog.SALARY_COMPLETED));
        Map<String, BigDecimal> penalties = errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(workspaceId)
                .stream().collect(java.util.stream.Collectors.toMap(
                        ErrorLogRepository.UserPenaltyProjection::getUserId,
                        p -> BigDecimal.valueOf(p.getTotalPenalty())));

        // msg#19
        if (completed.isEmpty()) {
            throw new AppException(ErrorCode.PAYROLL_NO_COMPLETED_TASKS);
        }

        // msg#20 — D9 promoted finding: missing config is the common case, not an error.
        String profileId = payrollCycleResolver.resolveProfileId(workspace);
        BonusConfig bonusConfig = bonusConfigRepository.findByProfileId(profileId).orElse(null);

        // msg#21: acquire lock BEFORE re-checking (msg#21's own annotation: "chống 2 admin bấm cùng lúc").
        payrollLockRepository.acquireAdvisoryLock(PayrollCycleResolver.advisoryLockKey(workspaceId, cycle));

        // msg#22-23: authoritative re-check, inside the lock.
        payrollLockRepository.findByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId)
                .filter(lock -> Boolean.TRUE.equals(lock.getIsLocked()))
                .ifPresent(lock -> {
                    throw new AppException(ErrorCode.PAYROLL_CALCULATION_RACE_LOST);
                });

        // msg#24
        monthlyBonusRepository.deleteByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year());
        monthlyRankRepository.deleteByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year());

        // msg#25: MonthlyRank — population = union(completed, penalized), rank="UNRANKED" per D8 shadow mode.
        Set<String> rankedUserIds = new HashSet<>(completed.keySet());
        rankedUserIds.addAll(penalties.keySet());
        LocalDateTime now = LocalDateTime.now(clock);
        Map<String, Integer> shadowGradeDistribution = new HashMap<>();
        for (String userId : rankedUserIds) {
            int totalTasks = completed.containsKey(userId) ? completed.get(userId).getTaskCount().intValue() : 0;
            int totalPenalty = penalties.getOrDefault(userId, BigDecimal.ZERO).intValue();
            double errorRate = RankGrader.errorRateOf(totalPenalty, totalTasks);
            String wouldBeGrade = RankGrader.grade(errorRate);
            shadowGradeDistribution.merge(wouldBeGrade, 1, Integer::sum);

            monthlyRankRepository.save(MonthlyRank.builder()
                    .userId(userId)
                    .month(cycle.month())
                    .year(cycle.year())
                    .workspaceId(workspaceId)
                    .totalTasks(totalTasks)
                    .totalPenalty(totalPenalty)
                    .errorRate(errorRate)
                    // D8 shadow mode: the letter is NEVER stored this phase, regardless of what
                    // wouldBeGrade computed above — only the shadow-mode log line (below) sees it.
                    .rank("UNRANKED")
                    .isLocked(false)
                    .payrollLockId(null) // D10 — backfilled after the lock row exists.
                    .profileId(profileId)
                    .build());
        }
        log.info("[F13 D8 shadow] workspace={} cycle={}/{} would-be rank distribution={}",
                workspaceId, cycle.month(), cycle.year(), shadowGradeDistribution);

        // msg#25 continued: top-N MonthlyBonus, ranked by completed revenue descending.
        List<MonthlyBonus> bonuses = createTopNBonuses(bonusConfig, completed, cycle, workspaceId, profileId, now);

        // msg#26: PayrollLock upsert — LAST create of the transaction.
        PayrollLock lock = payrollLockRepository.findByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId)
                .orElseGet(() -> PayrollLock.builder()
                        .month(cycle.month())
                        .year(cycle.year())
                        .workspaceId(workspaceId)
                        .profileId(profileId)
                        .build());
        lock.setIsLocked(true);
        lock.setLockedBy(callerUserId);
        lock.setLockedAt(now);
        lock = payrollLockRepository.save(lock);

        // D10 backfill — MonthlyRank.payrollLockId, now that the lock row has an id.
        monthlyRankRepository.backfillPayrollLockId(workspaceId, cycle.month(), cycle.year(), lock.getId());

        // msg#27
        // P7 F1 — best-effort: audit hỏng KHÔNG được kéo theo rollback nghiệp vụ. Khối try/catch này chỉ
        // có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy lúc flush, sau khi catch
        // đã đóng. Bỏ REQUIRES_NEW đi thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
            "payroll.bonus_calculated", "PayrollLock", lock.getId());
        } catch (RuntimeException e) {
            log.warn("payroll.bonus.audit_write_failed action=calculated", e);
        }

        // msg#28-29
        return bonuses.stream().map(MonthlyBonusResponse::fromEntity).toList();
    }

    @Override
    @Transactional
    public void revert(String callerUserId, String workspaceId) {
        // msg#50-51: workspace-not-found/DB-error diverge from the diagram's "soft failure" shape here —
        // this codebase has no precedent anywhere (F01-F12) for a success:false envelope, every other
        // guard failure throws AppException + a dedicated ErrorCode mapped by GlobalExceptionHandler.
        // Reproducing a one-off response shape would be a NEW convention, not a faithful translation.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): hoàn thưởng/mở khoá kỳ — cùng luật Profile ADMIN với calculate.
        profileAccessService.verifyAccess(callerUserId, workspace.getProfileId(), ProfileRole.ADMIN);
        // AF A2.2 (OPEN_ITEMS N44 (2)(3)): hoàn thưởng/mở khoá kỳ là đường GHI của PAYROLL_FULL — cùng khuôn calculate.
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "PAYROLL_FULL");
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        // Unlocking under recorded payments would delete the bonus those rows paid out — revert them first.
        // Checked under the same advisory lock confirmPayment takes, so no payment lands between check and unlock.
        payrollLockRepository.acquireAdvisoryLock(PayrollCycleResolver.advisoryLockKey(workspaceId, cycle));
        if (payrollRepository.existsByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year())) {
            throw new AppException(ErrorCode.PAYROLL_HAS_PAYMENTS);
        }

        // msg#52: deleteMany bonus + rank + lock — deleting the lock IS the unlock (state diagram §4).
        monthlyBonusRepository.deleteByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year());
        monthlyRankRepository.deleteByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year());
        payrollLockRepository.deleteByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId);

        // msg#53
        // P7 F1 — TRẦN, không bọc. Luật ở javadoc AuditLogService, cả hai vế đúng ở đây:
        // (a) msg#52 xoá CỨNG ba bảng cùng lúc (MonthlyBonus + MonthlyRank + PayrollLock). Sau lượt này
        //     chu kỳ trông y hệt một chu kỳ CHƯA từng tính bonus — không cột nào, không hàng nào còn nói
        //     rằng đã có một lượt tính rồi bị huỷ. Khác calculate() ngay trên, nơi ba bảng đó ĐƯỢC TẠO
        //     và chính chúng là vết.
        // (b) method này CÓ @Transactional, nên ném thật sự rollback được cả ba lệnh deleteMany.
        // Đổi từ best-effort sang trần ngày 2026-09-03 khi luật được viết ra; xem HISTORY §13.16.
        auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                "payroll.bonus_reverted", "Workspace", workspaceId);
    }

    @Override
    public PayrollLockStatusResponse getLockStatus(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        // AF A2.2: đọc trạng thái khoá kỳ thuộc PAYROLL_FULL (đọc ⇒ chỉ gate tính năng, GRACE vẫn xem được — D6).
        entitlementsService.requireFeature(workspace.getProfileId(), "PAYROLL_FULL");
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        return payrollLockRepository.findByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId)
                .map(PayrollLockStatusResponse::fromEntity)
                .orElseGet(() -> PayrollLockStatusResponse.unlocked(cycle.month(), cycle.year()));
    }

    private List<MonthlyBonus> createTopNBonuses(BonusConfig config,
                                                  Map<String, TaskRepository.AssigneeRevenueProjection> completed,
                                                  PayrollCycleResolver.Cycle cycle,
                                                  String workspaceId, String profileId, LocalDateTime now) {
        List<MonthlyBonus> created = new ArrayList<>();
        if (config == null) {
            return created; // D9 promoted finding: no config = no bonus rows, calculation still succeeds.
        }

        List<Map.Entry<String, TaskRepository.AssigneeRevenueProjection>> ranked = completed.entrySet().stream()
                .sorted((a, b) -> b.getValue().getTotalValue().compareTo(a.getValue().getTotalValue()))
                .toList();

        record Tier(int rank, boolean enabled, BigDecimal percent) {
        }
        List<Tier> tiers = List.of(
                new Tier(1, Boolean.TRUE.equals(config.getTop1Enabled()), config.getTop1Percent()),
                new Tier(2, Boolean.TRUE.equals(config.getTop2Enabled()), config.getTop2Percent()),
                new Tier(3, Boolean.TRUE.equals(config.getTop3Enabled()), config.getTop3Percent())
        );

        for (Tier tier : tiers) {
            if (!tier.enabled() || tier.rank() > ranked.size()) {
                continue;
            }
            var entry = ranked.get(tier.rank() - 1);
            BigDecimal revenue = entry.getValue().getTotalValue();
            BigDecimal percent = tier.percent() != null ? tier.percent() : BigDecimal.ZERO;
            BigDecimal bonusAmount = revenue.multiply(percent)
                    .divide(BigDecimal.valueOf(100), revenue.scale(), RoundingMode.HALF_UP);

            created.add(monthlyBonusRepository.save(MonthlyBonus.builder()
                    .userId(entry.getKey())
                    .month(cycle.month())
                    .year(cycle.year())
                    .rank(tier.rank())
                    .revenue(revenue)
                    .executionTimeHours(0d) // D7 — legacy-only value, F13's flow does not reconstruct it.
                    .bonusPercent(percent)
                    .bonusAmount(bonusAmount)
                    .calculatedAt(now)
                    .workspaceId(workspaceId)
                    .profileId(profileId)
                    .build()));
        }
        return created;
    }

    private Map<String, TaskRepository.AssigneeRevenueProjection> toMap(
            List<TaskRepository.AssigneeRevenueProjection> projections) {
        Map<String, TaskRepository.AssigneeRevenueProjection> map = new HashMap<>();
        for (TaskRepository.AssigneeRevenueProjection p : projections) {
            map.put(p.getAssigneeId(), p);
        }
        return map;
    }
}
