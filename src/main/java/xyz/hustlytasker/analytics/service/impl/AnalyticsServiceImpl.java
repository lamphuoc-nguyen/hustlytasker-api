package xyz.hustlytasker.analytics.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.analytics.dto.response.AnalyticsEntryResponse;
import xyz.hustlytasker.analytics.dto.response.UserPerformanceResponse;
import xyz.hustlytasker.analytics.service.AnalyticsService;
import xyz.hustlytasker.analytics.util.UserDisplayName;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery.ReportScope;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.scope.ResolvedViewScope;
import xyz.hustlytasker.task.scope.ViewKey;
import xyz.hustlytasker.task.scope.ViewLocation;
import xyz.hustlytasker.task.scope.ViewScopeResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.text.Collator;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * P4 Giai đoạn D + E — cụm {@code AnalyticsActions}: {@code getAnalyticsData} (D) · {@code getUserPerformanceScore} (E).
 *
 * <p><b>Round A2 (owner Q3, 2026-10-12): điểm phạt / sổ ghi lỗi đã gỡ khỏi hệ thống.</b> {@code getUserErrorDetails},
 * {@code removeErrorLog}, {@code getStaffErrorLogsDetail} và mọi lượt đọc {@code ErrorLog}/{@code ErrorDictionary} không còn; bảng
 * tổng hợp chỉ còn những người có task hoàn tất, và hồ sơ chỉ còn số task hoàn tất.
 *
 * <p><b>Round B (plan §4.6, 2026-10-13): theo kỳ lương.</b> Cả hai đếm task của MỘT kỳ ({@code periodId}, hoặc kỳ mặc định của
 * {@code PayrollPeriodQuery.reportScope}); {@code periodId=all} hoặc workspace chưa có kỳ nào ⇒ cả workspace như trước.
 *
 * <h2>{@code D4} — không một {@code catch} nào ở lớp này trả về mảng rỗng</h2>
 * Các server action tương ứng của hệ cũ đều bọc thân hàm trong {@code try { ... } catch(e) { return [] }}. Đây là chỗ bản port
 * <b>cố ý lệch</b> khỏi cả diagram (msg#19) lẫn hệ cũ: mảng rỗng khi DB hỏng là nói dối bằng dữ liệu, và ở hệ cũ cái
 * {@code catch} đó còn nuốt cả {@code SECURITY_VIOLATION} — người không đủ quyền và một workspace chưa có dữ liệu nhận CÙNG một
 * response. Bản port để lỗi đi ra thật: {@code 1103} cho quyền, {@code 500} cho hỏng hóc.
 *
 * <h2>Không cache — khác Giai đoạn C có chủ đích</h2>
 * Bảng vàng cache Redis 24 giờ vì hệ cũ bọc nó trong {@code unstable_cache(revalidate 86400)} ({@code Q-P4-5}). Cụm này thì
 * <b>không</b>: {@code getAnalyticsData} là một lượt đọc thẳng, và {@code /admin/analytics} khai {@code force-dynamic}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AnalyticsServiceImpl implements AnalyticsService {

    private final TaskRepository taskRepository;
    private final UserRepository userRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final EntitlementsService entitlementsService;
    /** Round B (plan §4.6): the period a report covers — {@link PayrollPeriodQuery#reportScope}. */
    private final PayrollPeriodQuery payrollPeriodQuery;
    /**
     * Video review R2 (SPEC.md §3.2, D6): Workload is the caller's VIEW_WORKLOAD scope ∩ the project / subfolder open — the
     * ADMIN-only guard is gone; an Editor sees their own row, a Supervisor their managed projects.
     */
    private final ViewScopeResolver viewScopeResolver;

    /**
     * {@code D3}/{@code D5}. Guard {@code ADMIN} (msg#15/#18) — <b>một cổng, không hai</b>: hệ cũ gọi
     * {@code verifyWorkspaceAccess(ADMIN)} ở TRANG rồi lặp lại y hệt trong action (msg#18 vẽ
     * "verifyWorkspaceAccess ADMIN lần 2"). Ở bản HTTP, trang và action là cùng một lượt gọi, nên
     * lớp thứ hai không còn gì để bảo vệ.
     */
    @Override
    @Transactional(readOnly = true)
    public List<AnalyticsEntryResponse> getAnalyticsData(String callerUserId, String workspaceId, String periodId,
                                                         Integer clientId, String projectFolderId) {
        // Video review R2: member + VIEW_WORKLOAD (1615 when OFF or the location is outside the grant), not ADMIN.
        ResolvedViewScope view = viewScopeResolver.resolve(callerUserId, workspaceId, ViewKey.WORKLOAD,
                ViewLocation.of(clientId, projectFolderId));
        requireAnalyticsFeature(workspaceId);
        // Round B: the period AFTER the access check and the plan gate — a stranger gets 1103, never 1603.
        ReportScope scope = payrollPeriodQuery.reportScope(workspaceId, periodId);

        // D5 — the F13 aggregate (`taskCount` in the same pass), now inside the resolved scope IN SQL (R2, P04): OWN = the
        // caller's own row only, PROJECTS = those projects, a subfolder = that subfolder. `totalValue` is ignored on
        // purpose — this table has no money column, unlike the leaderboard.
        List<TaskRepository.AssigneeRevenueProjection> rows = taskRepository.sumValueByAssigneeInScope(workspaceId,
                TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES, scope.wholeWorkspace(),
                scope.wholeWorkspace() ? "" : scope.periodId(),
                view.anyClient(), view.clientIdsParam(), view.anyOwner(), view.ownUserIdParam(),
                view.anyFolder(), view.projectFolderIdParam());
        Map<String, Long> completedByUserId = new HashMap<>();
        for (TaskRepository.AssigneeRevenueProjection p : rows) {
            completedByUserId.put(p.getAssigneeId(), p.getTaskCount());
        }
        // Round A2 (Q3): the population was "completed tasks ∪ error-log rows"; error logs are gone, so it is the first set only.
        if (completedByUserId.isEmpty()) {
            return List.of();
        }

        // KHONG lọc `role = USER` — khác bảng vàng (`C2`). Hệ cũ viết
        // `user.findMany({ where: { id: { in: userIds } } })` không kèm role, nên một ADMIN có task
        // hoàn tất VẪN hiện trên bảng phân tích trong khi không lên bảng vàng. Hai màn hình, hai tập
        // người — thêm bộ lọc "cho nhất quán" sẽ làm biến mất những hàng admin đang nhìn thấy.
        List<User> users = userRepository.findAllById(completedByUserId.keySet());

        // Collator KHONG thread-safe — instance riêng cho mỗi lượt, không static shared (cùng C).
        Collator vietnameseCollator = Collator.getInstance(Locale.forLanguageTag("vi"));
        // Round A2 (Q3): the default order was "penalty desc"; with no penalty the table sorts by completed tasks desc, then
        // name — a stable order the tests can pin (two rows with the same count never swap between calls).
        Comparator<AnalyticsEntryResponse> byCompletedDescThenName =
                Comparator.comparingLong(AnalyticsEntryResponse::getCompletedTasks).reversed()
                        .thenComparing(AnalyticsEntryResponse::getUsername, vietnameseCollator);

        return users.stream()
                .map(u -> AnalyticsEntryResponse.builder()
                        .id(u.getId())
                        .username(UserDisplayName.displayNameFirst(u))
                        .completedTasks(completedByUserId.getOrDefault(u.getId(), 0L))
                        .build())
                .sorted(byCompletedDescThenName)
                .toList();
    }

    /**
     * {@code E1}/{@code E3}. Guard hai nhánh, xem {@link #verifyAdminOrSelf}.
     */
    @Override
    @Transactional(readOnly = true)
    public UserPerformanceResponse getUserPerformanceScore(String callerUserId, String workspaceId,
                                                            String targetUserId, String periodId) {
        ResolvedViewScope view = verifyAdminOrSelf(callerUserId, workspaceId, targetUserId);
        ReportScope scope = payrollPeriodQuery.reportScope(workspaceId, periodId);

        // `ANALYTICS_COMPLETED_STATUSES`, KHÔNG `SALARY_COMPLETED` — hợp đồng riêng (`P4-12`); spec v2 R10: chỉ Hoàn tất
        // là "đã hoàn tất", Revision không còn được đếm.
        // The personal profile and MCP get_my_performance obey the same live Analytics grant as the charts.
        long taskCount = taskRepository.sumValueByAssigneeInScope(workspaceId, TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES,
                            scope.wholeWorkspace(), scope.wholeWorkspace() ? "" : scope.periodId(),
                            view.anyClient(), view.clientIdsParam(), false, targetUserId,
                            view.anyFolder(), view.projectFolderIdParam()).stream()
                    .mapToLong(TaskRepository.AssigneeRevenueProjection::getTaskCount).sum();

        return UserPerformanceResponse.builder()
                .taskCount(taskCount)
                .periodId(scope.periodId())
                .periodName(scope.periodName())
                .periodStatus(scope.periodStatusName())
                .periodDefaulted(scope.periodDefaulted())
                .build();
    }

    /**
     * {@code E2} — guard của hồ sơ nhân sự (msg#31): <b>ADMIN của workspace HOẶC chính người đó</b>.
     *
     * <p><b>Hai lời gọi, không một biểu thức.</b> Bậc một chặn người ngoài workspace — và nó phải
     * chạy TRƯỚC, vô điều kiện: gộp thành {@code isAdmin || isSelf} thì một người hoàn toàn xa lạ chỉ
     * cần truyền {@code targetUserId} là chính mình để qua cổng. Bậc hai chỉ áp khi đang xem hồ sơ
     * người khác.
     *
     * <p>⚠️ Nhánh ADMIN này là thứ hệ cũ <b>có trong code mà chưa bao giờ chạy</b> ({@code P4-18}:
     * {@code isGlobalAdmin} hard-code {@code false} từ Sprint Z ⇒ admin xem người khác nhận panel
     * trắng). Bản port khôi phục theo diagram msg#31 và theo đúng ghi chú sửa lỗi mà chính hệ cũ để
     * lại. Đọc finding đó trước khi "sửa cho khớp hệ cũ".
     */
    private ResolvedViewScope verifyAdminOrSelf(String callerUserId, String workspaceId, String targetUserId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        ResolvedViewScope view = viewScopeResolver.resolve(callerUserId, workspaceId, ViewKey.ANALYTICS, ViewLocation.none());
        if (!callerUserId.equals(targetUserId)) {
            workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
            // Video review R2 (D6): another person's figure is Analytics data — the caller's VIEW_ANALYTICS must reach other
            // people (OWN never shows someone else: 1615), and it counts only inside that scope.
            if (view.ownOnly()) {
                throw new AppException(ErrorCode.VIEW_NOT_PERMITTED);
            }
        }
        requireAnalyticsFeature(workspaceId);
        return view;
    }

    /**
     * AF A2.1 (OPEN_ITEMS N44 (1)): KPI/phân tích là tính năng Agency+ (bảng giá bán cho Agency). Đứng SAU verifyAccess: người
     * ngoài workspace nhận lỗi quyền, không phải trạng thái gói của người khác.
     */
    private void requireAnalyticsFeature(String workspaceId) {
        String profileId = workspaceRepository.findById(workspaceId)
                .map(xyz.hustlytasker.tenant.entity.Workspace::getProfileId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        entitlementsService.requireFeature(profileId, "ANALYTICS");
    }
}
