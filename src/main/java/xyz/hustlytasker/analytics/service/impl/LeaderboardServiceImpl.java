package xyz.hustlytasker.analytics.service.impl;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.analytics.dto.response.LeaderboardEntryResponse;
import xyz.hustlytasker.analytics.service.LeaderboardService;
import xyz.hustlytasker.analytics.util.UserDisplayName;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.ReportScope;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.scope.MoneyVisibility;
import xyz.hustlytasker.task.scope.ResolvedViewScope;
import xyz.hustlytasker.task.scope.ViewKey;
import xyz.hustlytasker.task.scope.ViewLocation;
import xyz.hustlytasker.task.scope.ViewScopeResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.math.BigDecimal;
import java.text.Collator;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * P4 Giai đoạn C — {@code getLeaderboard} + {@code refresh}.
 *
 * <h2>Population: hợp của HAI tập {@code userId}</h2>
 * {@code Leaderboard.tsx}: {@code userIds = Set(...completedTasksAggregate, ...errorLogsAggregate,
 * ...pendingTasksAggregate)}, rồi lọc {@code role: 'USER'}. Round A2 (owner Q3, 2026-10-12): điểm phạt / sổ ghi lỗi đã gỡ khỏi
 * hệ thống, nên nguồn {@code errorLogsAggregate} không còn — bảng là hợp của doanh thu đã hoàn tất và doanh thu đang chờ. Điểm
 * (thứ tự) chưa bao giờ đọc điểm phạt: doanh thu giảm dần, rồi số task, rồi tên. Bỏ một trong hai nguồn còn lại sẽ làm rơi
 * người chỉ có task đang chờ.
 *
 * <h2>Round B (plan §4.6, 2026-10-13): một bảng cho mỗi kỳ lương</h2>
 * Hai tổng chỉ cộng task của kỳ đã resolve ({@code PayrollPeriodQuery.reportScope}); không có kỳ (cả workspace) thì như trước.
 * Cache khoá theo kỳ ĐÃ resolve — xem {@link #cacheKey}; "Làm mới" xoá bảng của mọi kỳ trong workspace.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeaderboardServiceImpl implements LeaderboardService {

    /** {@code slice(0, 10)} của hệ cũ. */
    private static final int TOP_N = 10;

    /** {@code C4} — {@code Q-P4-5} = (a): TTL lấy theo CODE hệ cũ (86400s), không theo chú thích
     * "15 phút" của nó ({@code P4-13}). */
    private static final Duration CACHE_TTL = Duration.ofHours(24);

    /** {@code C4} — khoá mang {@code workspaceId} cho CẢ đọc lẫn xoá, không chép lỗ tag toàn cục
     * ({@code P4-8}) của hệ cũ. */
    private static final String CACHE_KEY_PREFIX = "leaderboard:v2:";

    /** So doanh thu hệ cũ: {@code Math.abs(b.revenue - a.revenue) > 0.01}. */
    private static final BigDecimal REVENUE_EPSILON = new BigDecimal("0.01");

    private static final TypeReference<List<LeaderboardEntryResponse>> CACHE_LIST_TYPE = new TypeReference<>() {
    };

    private final TaskRepository taskRepository;
    private final UserRepository userRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final RateLimitService rateLimitService;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;
    /** Round B (plan §4.6): the period a board covers — {@link PayrollPeriodQuery#reportScope}. */
    private final PayrollPeriodQuery payrollPeriodQuery;
    /** Video review R2 (SPEC.md §3.2): VIEW_ANALYTICS scope + VIEW_MONEY masking — the MEMBER-wide pay leak is closed. */
    private final ViewScopeResolver viewScopeResolver;

    /**
     * {@code C1}. Guard {@code MEMBER} — bảng vàng hiển thị cho MỌI thành viên, không riêng ADMIN
     * (khác cụm {@code AnalyticsActions}/{@code D3}), xem javadoc {@code analytics/package-info}.
     */
    @Override
    @Transactional(readOnly = true)
    public LeaderboardReport getLeaderboard(String callerUserId, String workspaceId, String periodId, Integer clientId,
                                            String projectFolderId) {
        // Video review R2: member + VIEW_ANALYTICS ∩ location (1615), before anything is read or cached.
        ResolvedViewScope view = viewScopeResolver.resolve(callerUserId, workspaceId, ViewKey.ANALYTICS,
                ViewLocation.of(clientId, projectFolderId));
        requireAnalyticsFeature(workspaceId);
        // Round B: resolved BEFORE the cache — the key carries the resolved period, and a foreign/unknown period is 1603
        // before anything is read (never a cached board of another period or workspace).
        ReportScope scope = payrollPeriodQuery.reportScope(workspaceId, periodId);

        List<LeaderboardEntryResponse> board;
        if (view.wholeWorkspace()) {
            // Only the unbounded board is cached (raw, before masking); a bounded one is read live, so a narrowed grant
            // can never be answered from a wider board.
            String key = cacheKey(workspaceId, scope.periodId());
            board = readCache(key);
            if (board == null) {
                board = compute(workspaceId, scope, view, null);
                writeCache(key, board);
            }
        } else {
            board = compute(workspaceId, scope, view, null);
        }
        return new LeaderboardReport(scope, present(callerUserId, workspaceId, scope, view, board));
    }

    /**
     * Money masking and the final order (R2, P05). VIEW_MONEY = WORKSPACE: the board as computed. PROJECTS: other people's
     * sums are recomputed over the money projects only (inside the same view scope). OFF: other people's sums are null. The
     * caller's own row always keeps their own pay. When any row hides its sums, the board ranks by task count then name.
     */
    private List<LeaderboardEntryResponse> present(String callerUserId, String workspaceId, ReportScope scope,
                                                   ResolvedViewScope view, List<LeaderboardEntryResponse> board) {
        MoneyVisibility money = view.money();
        if (money.workspaceWide()) {
            return board.stream().sorted(byRevenueThenTaskCountThenName()).limit(TOP_N).toList();
        }
        Map<String, LeaderboardEntryResponse> moneyRows = new HashMap<>();
        if (money.any()) {
            Set<Integer> bound = new HashSet<>(money.clientIds());
            if (!view.anyClient()) {
                bound.retainAll(view.clientIds());
            }
            if (!bound.isEmpty()) {
                compute(workspaceId, scope, view, bound).forEach(e -> moneyRows.put(e.getUserId(), e));
            }
        }
        boolean anyHidden = false;
        List<LeaderboardEntryResponse> shown = new ArrayList<>();
        for (LeaderboardEntryResponse e : board) {
            LeaderboardEntryResponse copy = LeaderboardEntryResponse.builder().userId(e.getUserId()).username(e.getUsername())
                    .avatarUrl(e.getAvatarUrl()).taskCount(e.getTaskCount()).revenue(e.getRevenue())
                    .pendingRevenue(e.getPendingRevenue()).tentativeRevenue(e.getTentativeRevenue()).build();
            if (!callerUserId.equals(e.getUserId())) {
                LeaderboardEntryResponse covered = moneyRows.get(e.getUserId());
                if (covered != null) {
                    copy.setRevenue(covered.getRevenue());
                    copy.setPendingRevenue(covered.getPendingRevenue());
                    copy.setTentativeRevenue(covered.getTentativeRevenue());
                } else if (money.any()) {
                    copy.setRevenue(BigDecimal.ZERO);
                    copy.setPendingRevenue(BigDecimal.ZERO);
                    copy.setTentativeRevenue(BigDecimal.ZERO);
                } else {
                    copy.setRevenue(null);
                    copy.setPendingRevenue(null);
                    copy.setTentativeRevenue(null);
                    anyHidden = true;
                }
            }
            shown.add(copy);
        }
        Comparator<LeaderboardEntryResponse> order = anyHidden ? byTaskCountThenName() : byRevenueThenTaskCountThenName();
        return shown.stream().sorted(order).limit(TOP_N).toList();
    }

    /**
     * {@code C5}/{@code C6}. Guard NGAY DÒNG ĐẦU ({@code C5}) — hệ cũ từng để đây là server action
     * công khai không cần tài khoản, vá ở {@code SWEEP-2026-07-30}. Cooldown 30 giây/workspace trước
     * khi kiểm gì khác — mã lỗi riêng, không {@code TOO_MANY_REQUESTS} (xem javadoc
     * {@code RateLimitService.isLeaderboardRefreshAllowed}).
     *
     * <p>⚠️ Lớp guard thứ hai của hệ cũ ({@code isSessionLive}, gate impersonation) KHÔNG port được —
     * {@code P5 · Impersonation} = 0 file ({@code P4-9}). Ghi nợ ở đây để ngày {@code P5} ra đời không
     * ai quên đường này cần thêm gate.
     *
     * <p>Chỉ XOÁ cache, không tính lại ngay — đúng ngữ nghĩa {@code revalidateTag('leaderboard')} của
     * hệ cũ (đánh dấu cũ, lượt ĐỌC kế tiếp mới tính lại).
     */
    @Override
    public void refresh(String callerUserId, String workspaceId) {
        viewScopeResolver.resolve(callerUserId, workspaceId, ViewKey.ANALYTICS, ViewLocation.none());
        requireAnalyticsFeature(workspaceId);
        if (!rateLimitService.isLeaderboardRefreshAllowed(workspaceId)) {
            throw new AppException(ErrorCode.LEADERBOARD_REFRESH_COOLDOWN);
        }
        // Round B: one board per period — "Làm mới" drops them all (and the whole-workspace one), never another workspace's.
        List<String> keys = new ArrayList<>();
        keys.add(cacheKey(workspaceId, null));
        payrollPeriodQuery.listPeriods(workspaceId).forEach(p -> keys.add(cacheKey(workspaceId, p.id())));
        evictCache(workspaceId, keys);
    }

    /**
     * Round B: the board of {@code scope} — live task values of that period ({@code Task.payrollPeriodId}), not the Lock
     * snapshot; the whole workspace when {@code scope} has no period (as before periods existed).
     */
    /**
     * Every person on the board (not ranked, not cut to the top 10) inside {@code view}; {@code moneyClients} narrows the
     * sums further to those projects (VIEW_MONEY = PROJECTS), null = the view's own bound.
     */
    private List<LeaderboardEntryResponse> compute(String workspaceId, ReportScope scope, ResolvedViewScope view,
                                                   Set<Integer> moneyClients) {
        List<TaskRepository.AssigneeRevenueProjection> completed =
                sum(workspaceId, scope, view, moneyClients, TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES);
        // Spec v2 R10: the same pending-pay set payroll sums (no Quá hạn), disjoint from the revenue set above.
        List<TaskRepository.AssigneeRevenueProjection> pending =
                sum(workspaceId, scope, view, moneyClients, TaskStatusCatalog.PENDING_PAY);

        Map<String, TaskRepository.AssigneeRevenueProjection> completedByUserId = completed.stream()
                .collect(Collectors.toMap(TaskRepository.AssigneeRevenueProjection::getAssigneeId, p -> p));
        Map<String, BigDecimal> pendingByUserId = new HashMap<>();
        for (TaskRepository.AssigneeRevenueProjection p : pending) {
            pendingByUserId.put(p.getAssigneeId(), p.getTotalValue());
        }

        // Hợp của hai nguồn — xem javadoc lớp này. Bỏ bất kỳ nguồn nào cũng làm rơi một nhóm người.
        Set<String> userIds = new HashSet<>();
        userIds.addAll(completedByUserId.keySet());
        userIds.addAll(pendingByUserId.keySet());

        if (userIds.isEmpty()) {
            return List.of();
        }

        // Hệ cũ: `user.findMany({ where: { id: { in: userIds }, role: 'USER' } })`.
        List<User> users = userRepository.findAllById(userIds).stream()
                .filter(u -> u.getRole() == UserRole.USER)
                .toList();

        // Ranked and cut to the top 10 by present(), after money masking (R2) — the cache keeps the whole population.
        return users.stream()
                .map(u -> toEntry(u, completedByUserId.get(u.getId()), pendingByUserId.get(u.getId())))
                .sorted(byRevenueThenTaskCountThenName())
                .toList();
    }

    /** revenue ↓ → task count ↓ → name ↑ (Collator is not thread-safe: one per call). */
    private Comparator<LeaderboardEntryResponse> byRevenueThenTaskCountThenName() {
        Collator vietnameseCollator = Collator.getInstance(Locale.forLanguageTag("vi"));
        return (a, b) -> {
            int revenueCompare = compareRevenueDesc(a.getRevenue(), b.getRevenue());
            if (revenueCompare != 0) {
                return revenueCompare;
            }
            int taskCountCompare = Long.compare(b.getTaskCount(), a.getTaskCount());
            if (taskCountCompare != 0) {
                return taskCountCompare;
            }
            return vietnameseCollator.compare(a.getUsername(), b.getUsername());
        };
    }

    /** R2: the order of a board whose sums are (partly) hidden — task count ↓ → name ↑, so it reveals no hidden figure. */
    private Comparator<LeaderboardEntryResponse> byTaskCountThenName() {
        Collator vietnameseCollator = Collator.getInstance(Locale.forLanguageTag("vi"));
        return (a, b) -> {
            int taskCountCompare = Long.compare(b.getTaskCount(), a.getTaskCount());
            if (taskCountCompare != 0) {
                return taskCountCompare;
            }
            return vietnameseCollator.compare(a.getUsername(), b.getUsername());
        };
    }

    /** The per-assignee sums inside the view scope (in SQL, R2 P04), optionally narrowed to {@code moneyClients}. */
    private List<TaskRepository.AssigneeRevenueProjection> sum(String workspaceId, ReportScope scope, ResolvedViewScope view,
                                                                Set<Integer> moneyClients, Collection<String> statuses) {
        boolean anyClient = moneyClients == null && view.anyClient();
        Collection<Integer> clientIds = moneyClients == null ? view.clientIdsParam() : moneyClients;
        return taskRepository.sumValueByAssigneeInScope(workspaceId, statuses, scope.wholeWorkspace(),
                scope.wholeWorkspace() ? "" : scope.periodId(), anyClient, clientIds,
                view.anyOwner(), view.ownUserIdParam(), view.anyFolder(), view.projectFolderIdParam());
    }

    private LeaderboardEntryResponse toEntry(User user, TaskRepository.AssigneeRevenueProjection completed,
                                              BigDecimal pending) {
        BigDecimal revenue = completed != null ? completed.getTotalValue() : BigDecimal.ZERO;
        long taskCount = completed != null ? completed.getTaskCount() : 0L;
        BigDecimal pendingRevenue = pending != null ? pending : BigDecimal.ZERO;

        return LeaderboardEntryResponse.builder()
                .userId(user.getId())
                .username(UserDisplayName.displayNameFirst(user))
                .avatarUrl(user.getAvatarUrl())
                .revenue(revenue)
                .pendingRevenue(pendingRevenue)
                .tentativeRevenue(revenue.add(pendingRevenue))
                .taskCount(taskCount)
                .build();
    }

    /** {@code b} lớn hơn {@code a} quá epsilon ⇒ {@code b} đứng trước (giảm dần). */
    private int compareRevenueDesc(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return a == null && b == null ? 0 : a == null ? 1 : -1;
        }
        if (a.subtract(b).abs().compareTo(REVENUE_EPSILON) <= 0) {
            return 0;
        }
        return b.compareTo(a);
    }

    /**
     * Cache là tối ưu hoá, không phải control an ninh — KHÁC {@code RateLimitService} (fail CLOSED).
     * Redis lỗi ở đây chỉ nên làm rơi về tính trực tiếp trên DB, không được làm hỏng cả endpoint.
     */
    private List<LeaderboardEntryResponse> readCache(String key) {
        try {
            String json = redisTemplate.opsForValue().get(key);
            if (json == null) {
                return null;
            }
            return objectMapper.readValue(json, CACHE_LIST_TYPE);
        } catch (Exception e) {
            log.warn("Leaderboard cache read failed for key {}", key, e);
            return null;
        }
    }

    private void writeCache(String key, List<LeaderboardEntryResponse> entries) {
        try {
            String json = objectMapper.writeValueAsString(entries);
            redisTemplate.opsForValue().set(key, json, CACHE_TTL);
        } catch (Exception e) {
            log.warn("Leaderboard cache write failed for key {}", key, e);
        }
    }

    private void evictCache(String workspaceId, Collection<String> keys) {
        try {
            redisTemplate.delete(keys);
        } catch (Exception e) {
            log.warn("Leaderboard cache evict failed for workspace {}", workspaceId, e);
        }
    }

    /**
     * {@code C4} + round B: {@code leaderboard:{workspaceId}} = the whole workspace (the pre-period key — what Redis holds at
     * deploy still means exactly that); {@code leaderboard:{workspaceId}:{periodId}} = one period. Package-private for the
     * tests that pin the key.
     */
    static String cacheKey(String workspaceId, String periodId) {
        return periodId == null ? CACHE_KEY_PREFIX + workspaceId : CACHE_KEY_PREFIX + workspaceId + ":" + periodId;
    }

    /**
     * AF A2.1 (OPEN_ITEMS N44 (1)): bảng vàng nằm trong cụm {@code ANALYTICS} của bảng giá (Agency+) — trước bản vá Studio
     * đọc/refresh tự do. Cùng khuôn {@code AnalyticsServiceImpl.requireAnalyticsFeature}: đứng SAU verifyAccess.
     */
    private void requireAnalyticsFeature(String workspaceId) {
        String profileId = workspaceRepository.findById(workspaceId)
                .map(xyz.hustlytasker.tenant.entity.Workspace::getProfileId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        entitlementsService.requireFeature(profileId, "ANALYTICS");
    }
}
