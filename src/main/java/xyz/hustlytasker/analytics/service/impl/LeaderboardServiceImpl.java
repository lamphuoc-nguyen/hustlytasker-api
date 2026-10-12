package xyz.hustlytasker.analytics.service.impl;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.analytics.dto.response.LeaderboardEntryResponse;
import xyz.hustlytasker.analytics.errorlog.LeaderboardErrorLogQuery;
import xyz.hustlytasker.analytics.service.LeaderboardService;
import xyz.hustlytasker.analytics.util.UserDisplayName;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.repository.TaskRepository;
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
 * <h2>Population: hợp của BA tập {@code userId}, đúng hệ cũ</h2>
 * {@code Leaderboard.tsx}: {@code userIds = Set(...completedTasksAggregate, ...errorLogsAggregate,
 * ...pendingTasksAggregate)}, rồi lọc {@code role: 'USER'}. Cả ba nguồn đều phải góp mặt — bỏ nguồn
 * nào cũng làm rơi một nhóm người khỏi bảng (người chỉ có task đang chờ, hoặc chỉ có lỗi, không có
 * doanh thu đã hoàn tất).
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
    private static final String CACHE_KEY_PREFIX = "leaderboard:";

    /** So doanh thu hệ cũ: {@code Math.abs(b.revenue - a.revenue) > 0.01}. */
    private static final BigDecimal REVENUE_EPSILON = new BigDecimal("0.01");

    private static final TypeReference<List<LeaderboardEntryResponse>> CACHE_LIST_TYPE = new TypeReference<>() {
    };

    private final TaskRepository taskRepository;
    private final LeaderboardErrorLogQuery leaderboardErrorLogQuery;
    private final UserRepository userRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final RateLimitService rateLimitService;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;

    /**
     * {@code C1}. Guard {@code MEMBER} — bảng vàng hiển thị cho MỌI thành viên, không riêng ADMIN
     * (khác cụm {@code AnalyticsActions}/{@code D3}), xem javadoc {@code analytics/package-info}.
     */
    @Override
    @Transactional(readOnly = true)
    public List<LeaderboardEntryResponse> getLeaderboard(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        requireAnalyticsFeature(workspaceId);

        List<LeaderboardEntryResponse> cached = readCache(workspaceId);
        if (cached != null) {
            return cached;
        }

        List<LeaderboardEntryResponse> computed = compute(workspaceId);
        writeCache(workspaceId, computed);
        return computed;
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
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        requireAnalyticsFeature(workspaceId);
        if (!rateLimitService.isLeaderboardRefreshAllowed(workspaceId)) {
            throw new AppException(ErrorCode.LEADERBOARD_REFRESH_COOLDOWN);
        }
        evictCache(workspaceId);
    }

    private List<LeaderboardEntryResponse> compute(String workspaceId) {
        List<TaskRepository.AssigneeRevenueProjection> completed = taskRepository
                .sumValueByAssigneeIdForStatuses(workspaceId, TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES);
        List<TaskRepository.AssigneeRevenueProjection> pending = taskRepository
                // Spec v2 R10: the same pending-pay set payroll sums (no Quá hạn), disjoint from the revenue set above.
                .sumValueByAssigneeIdForStatuses(workspaceId, TaskStatusCatalog.PENDING_PAY);
        Set<String> errorLogUserIds = leaderboardErrorLogQuery.userIdsWithErrorLogs(workspaceId);

        Map<String, TaskRepository.AssigneeRevenueProjection> completedByUserId = completed.stream()
                .collect(Collectors.toMap(TaskRepository.AssigneeRevenueProjection::getAssigneeId, p -> p));
        Map<String, BigDecimal> pendingByUserId = new HashMap<>();
        for (TaskRepository.AssigneeRevenueProjection p : pending) {
            pendingByUserId.put(p.getAssigneeId(), p.getTotalValue());
        }

        // Hợp của ba nguồn — xem javadoc lớp này. Bỏ bất kỳ nguồn nào cũng làm rơi một nhóm người.
        Set<String> userIds = new HashSet<>();
        userIds.addAll(completedByUserId.keySet());
        userIds.addAll(pendingByUserId.keySet());
        userIds.addAll(errorLogUserIds);

        if (userIds.isEmpty()) {
            return List.of();
        }

        // Hệ cũ: `user.findMany({ where: { id: { in: userIds }, role: 'USER' } })`.
        List<User> users = userRepository.findAllById(userIds).stream()
                .filter(u -> u.getRole() == UserRole.USER)
                .toList();

        // Collator KHÔNG thread-safe — tạo instance riêng cho mỗi lượt tính, không dùng static shared.
        Collator vietnameseCollator = Collator.getInstance(Locale.forLanguageTag("vi"));
        Comparator<LeaderboardEntryResponse> byRevenueThenTaskCountThenName = (a, b) -> {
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

        return users.stream()
                .map(u -> toEntry(u, completedByUserId.get(u.getId()), pendingByUserId.get(u.getId())))
                .sorted(byRevenueThenTaskCountThenName)
                .limit(TOP_N)
                .toList();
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
        if (a.subtract(b).abs().compareTo(REVENUE_EPSILON) <= 0) {
            return 0;
        }
        return b.compareTo(a);
    }

    /**
     * Cache là tối ưu hoá, không phải control an ninh — KHÁC {@code RateLimitService} (fail CLOSED).
     * Redis lỗi ở đây chỉ nên làm rơi về tính trực tiếp trên DB, không được làm hỏng cả endpoint.
     */
    private List<LeaderboardEntryResponse> readCache(String workspaceId) {
        try {
            String json = redisTemplate.opsForValue().get(cacheKey(workspaceId));
            if (json == null) {
                return null;
            }
            return objectMapper.readValue(json, CACHE_LIST_TYPE);
        } catch (Exception e) {
            log.warn("Leaderboard cache read failed for workspace {}", workspaceId, e);
            return null;
        }
    }

    private void writeCache(String workspaceId, List<LeaderboardEntryResponse> entries) {
        try {
            String json = objectMapper.writeValueAsString(entries);
            redisTemplate.opsForValue().set(cacheKey(workspaceId), json, CACHE_TTL);
        } catch (Exception e) {
            log.warn("Leaderboard cache write failed for workspace {}", workspaceId, e);
        }
    }

    private void evictCache(String workspaceId) {
        try {
            redisTemplate.delete(cacheKey(workspaceId));
        } catch (Exception e) {
            log.warn("Leaderboard cache evict failed for workspace {}", workspaceId, e);
        }
    }

    private String cacheKey(String workspaceId) {
        return CACHE_KEY_PREFIX + workspaceId;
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
