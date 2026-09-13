package xyz.hustlytasker.analytics.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.analytics.dto.response.AnalyticsEntryResponse;
import xyz.hustlytasker.analytics.dto.response.StaffErrorTaskResponse;
import xyz.hustlytasker.analytics.dto.response.UserErrorDetailResponse;
import xyz.hustlytasker.analytics.dto.response.UserPerformanceResponse;
import xyz.hustlytasker.analytics.entity.ErrorDictionary;
import xyz.hustlytasker.analytics.errorlog.ErrorLogAnalyticsQuery;
import xyz.hustlytasker.analytics.repository.ErrorDictionaryRepository;
import xyz.hustlytasker.analytics.service.AnalyticsService;
import xyz.hustlytasker.analytics.util.UserDisplayName;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * P4 Giai đoạn D + E — trọn cụm {@code AnalyticsActions}: {@code getAnalyticsData} ·
 * {@code getUserErrorDetails} · {@code removeErrorLog} (D) · {@code getUserPerformanceScore} ·
 * {@code getStaffErrorLogsDetail} (E).
 *
 * <h2>{@code D4} — không một {@code catch} nào ở lớp này trả về mảng rỗng</h2>
 * Cả ba server action tương ứng của hệ cũ đều bọc thân hàm trong
 * {@code try { ... } catch(e) { return [] }}. Đây là chỗ bản port <b>cố ý lệch</b> khỏi cả diagram
 * (msg#19 vẽ nguyên văn <i>"catch nuốt lỗi - trả mảng rỗng"</i>) lẫn hệ cũ. Lý do đã ghi ở
 * {@code D4}: mảng rỗng khi DB hỏng là nói dối bằng dữ liệu. Ở hệ cũ cái {@code catch} đó còn nuốt
 * cả {@code SECURITY_VIOLATION} của {@code verifyWorkspaceAccess} — người không đủ quyền và một
 * workspace chưa có dữ liệu nhận CÙNG một response, nên không đường nào phân biệt "bị từ chối" với
 * "chưa có gì". Bản port để lỗi đi ra thật: {@code 1103} cho quyền, {@code 500} cho hỏng hóc.
 *
 * <p>Giai đoạn E thêm một biến thể <b>tệ hơn</b> của cùng thói quen đó:
 * {@code getUserPerformanceScore} không trả mảng rỗng mà trả
 * {@code { taskCount: 0, totalPenalty: 0 }}. Một danh sách trống còn làm người đọc nghi ngờ; hai
 * con số 0 thì trông hoàn toàn hợp lệ — người có 40 task và 12 điểm phạt hiện thành người sạch
 * sẽ, và không có gì trên màn hình nói rằng đó là một lỗi.
 *
 * <h2>Không cache — khác Giai đoạn C có chủ đích</h2>
 * Bảng vàng cache Redis 24 giờ vì hệ cũ bọc nó trong {@code unstable_cache(revalidate 86400)}
 * ({@code Q-P4-5}). Cụm này thì <b>không</b>: {@code getAnalyticsData} là một lượt đọc thẳng, và
 * {@code /admin/analytics} khai {@code force-dynamic}. Thêm cache ở đây sẽ làm dữ liệu vừa gỡ lỗi
 * ({@code removeErrorLog}) không biến mất khỏi bảng — một hành vi mới, không phải tối ưu hoá.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AnalyticsServiceImpl implements AnalyticsService {

    private final TaskRepository taskRepository;
    private final ErrorLogAnalyticsQuery errorLogAnalyticsQuery;
    private final ErrorDictionaryRepository errorDictionaryRepository;
    private final UserRepository userRepository;
    // Giai đoạn E — CHỈ để resolve TÊN khách hàng/dự án hiển thị trên màn "Hồ sơ vi phạm".
    // Xem `analytics/package-info.java`: `task` không đọc được `Project` (cạnh `task -> crm` sẽ
    // đóng vòng với `crm -> task::repository` đã có từ F15), nên `analytics` phải tự đọc.
    private final ClientRepository clientRepository;
    private final ProjectRepository projectRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final AuditLogService auditLogService;
    private final EntitlementsService entitlementsService;

    /**
     * {@code D3}/{@code D5}. Guard {@code ADMIN} (msg#15/#18) — <b>một cổng, không hai</b>: hệ cũ gọi
     * {@code verifyWorkspaceAccess(ADMIN)} ở TRANG rồi lặp lại y hệt trong action (msg#18 vẽ
     * "verifyWorkspaceAccess ADMIN lần 2"). Ở bản HTTP, trang và action là cùng một lượt gọi, nên
     * lớp thứ hai không còn gì để bảo vệ.
     */
    @Override
    @Transactional(readOnly = true)
    public List<AnalyticsEntryResponse> getAnalyticsData(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        requireAnalyticsFeature(workspaceId);

        // D5 — TAI DUNG `sumValueByAssigneeIdForStatuses` (F13) nguyên vẹn: hệ cũ chỉ cần `_count.id`,
        // và câu query đó đã trả `taskCount` trong CÙNG một lượt. `totalValue` bị bỏ qua có chủ đích —
        // bảng phân tích không có cột tiền, khác hẳn bảng vàng.
        Map<String, Long> completedByUserId = new HashMap<>();
        for (TaskRepository.AssigneeRevenueProjection p :
                taskRepository.sumValueByAssigneeIdForStatuses(
                        workspaceId, TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES)) {
            completedByUserId.put(p.getAssigneeId(), p.getTaskCount());
        }

        Map<String, Long> penaltyByUserId = new HashMap<>();
        for (ErrorLogAnalyticsQuery.UserPenalty p : errorLogAnalyticsQuery.sumPenaltyByUserId(workspaceId)) {
            penaltyByUserId.put(p.userId(), p.totalPenalty());
        }

        // Hợp của HAI tập, đúng hệ cũ: người chỉ có lỗi (chưa hoàn tất task nào) vẫn phải lên bảng,
        // và người chỉ có task hoàn tất (chưa lỗi lần nào) cũng vậy. Chỉ HAI — bảng vàng của Giai
        // đoạn C hợp BA tập vì nó còn đọc thêm doanh thu đang chờ; ở đây không có nguồn thứ ba.
        Set<String> userIds = new HashSet<>(completedByUserId.keySet());
        userIds.addAll(penaltyByUserId.keySet());
        if (userIds.isEmpty()) {
            return List.of();
        }

        // KHONG lọc `role = USER` — khác bảng vàng (`C2`). Hệ cũ viết
        // `user.findMany({ where: { id: { in: userIds } } })` không kèm role, nên một ADMIN có task
        // hoàn tất VẪN hiện trên bảng phân tích trong khi không lên bảng vàng. Hai màn hình, hai tập
        // người — thêm bộ lọc "cho nhất quán" sẽ làm biến mất những hàng admin đang nhìn thấy.
        List<User> users = userRepository.findAllById(userIds);

        // Collator KHONG thread-safe — instance riêng cho mỗi lượt, không static shared (cùng C).
        Collator vietnameseCollator = Collator.getInstance(Locale.forLanguageTag("vi"));
        // Hệ cũ KHONG sắp xếp phía server (`findMany` không có `orderBy`) — thứ tự là thứ tự Postgres
        // trả về, tức không xác định. Bản port sắp xếp theo ĐÚNG thứ tự mặc định mà client đang áp
        // ngay khi bảng mở (`AnalyticsTable` khởi tạo SortingState là totalPenalty giảm dần), nên
        // người dùng thấy y hệt như cũ, còn API thì có một thứ tự ổn định để ghim bằng test. Tên làm
        // khoá phá hoà — không để hai hàng cùng điểm phạt đổi chỗ giữa hai lượt gọi.
        Comparator<AnalyticsEntryResponse> byPenaltyDescThenName =
                Comparator.comparingLong(AnalyticsEntryResponse::getTotalPenalty).reversed()
                        .thenComparing(AnalyticsEntryResponse::getUsername, vietnameseCollator);

        return users.stream()
                .map(u -> AnalyticsEntryResponse.builder()
                        .id(u.getId())
                        .username(UserDisplayName.displayNameFirst(u))
                        .completedTasks(completedByUserId.getOrDefault(u.getId(), 0L))
                        .totalPenalty(penaltyByUserId.getOrDefault(u.getId(), 0L))
                        .build())
                .sorted(byPenaltyDescThenName)
                .toList();
    }

    /**
     * {@code D2b}. Guard <b>hai nhánh</b> (msg#31), viết tách chứ không gộp: ai cũng phải là thành
     * viên workspace, và chỉ khi xem hồ sơ của NGƯỜI KHÁC mới cần thêm {@code ADMIN}. Gộp thành một
     * biểu thức {@code isAdmin || isSelf} sẽ làm mất chính điều đang bảo vệ: một người ngoài
     * workspace hoàn toàn có thể truyền {@code targetUserId} là chính mình.
     *
     * <p>Xem {@code P4-18}: nhánh admin ở hệ cũ đi qua {@code isGlobalAdmin} vốn hard-code
     * {@code false}, nên bản đang chạy chỉ cho chính chủ xem. Bản port khôi phục nhánh admin theo
     * đúng diagram và theo đúng ghi chú sửa lỗi mà chính hệ cũ để lại.
     */
    @Override
    @Transactional(readOnly = true)
    public List<UserErrorDetailResponse> getUserErrorDetails(String callerUserId, String workspaceId,
                                                             String targetUserId) {
        verifyAdminOrSelf(callerUserId, workspaceId, targetUserId);

        Map<String, ErrorLogAnalyticsQuery.ErrorPenalty> byErrorId = new HashMap<>();
        for (ErrorLogAnalyticsQuery.ErrorPenalty p :
                errorLogAnalyticsQuery.sumByErrorIdForUser(workspaceId, targetUserId)) {
            byErrorId.put(p.errorId(), p);
        }

        // Duyệt TU DIEN, không duyệt sổ lỗi — mã lỗi chưa vi phạm vẫn có mặt với 0/0. Xem javadoc
        // UserErrorDetailResponse; đây là chủ đích của hệ cũ, không phải thừa.
        List<ErrorDictionary> dictionary = errorDictionaryRepository.findByIsActiveTrue();

        Collator vietnameseCollator = Collator.getInstance(Locale.forLanguageTag("vi"));
        // Thứ tự hệ cũ, ba bậc: có vi phạm lên trước -> tần suất giảm dần -> mã lỗi tăng dần.
        // Bậc một KHONG thừa so với bậc hai: nó chia bảng thành hai khối để mắt tìm ngay được nhóm
        // đã vi phạm, và với dữ liệu thật (frequency luôn >= 1) hai bậc cho cùng kết quả — nhưng một
        // hàng frequency = 0 do dữ liệu cũ sẽ rơi đúng chỗ nhờ bậc một.
        Comparator<UserErrorDetailResponse> legacyOrder =
                Comparator.comparing((UserErrorDetailResponse r) -> r.getTotalFrequency() > 0).reversed()
                        .thenComparing(Comparator.comparingLong(UserErrorDetailResponse::getTotalFrequency).reversed())
                        .thenComparing(UserErrorDetailResponse::getCode, vietnameseCollator);

        return dictionary.stream()
                .map(d -> {
                    ErrorLogAnalyticsQuery.ErrorPenalty logged = byErrorId.get(d.getId());
                    return UserErrorDetailResponse.builder()
                            .errorId(d.getId())
                            .code(d.getCode())
                            .description(d.getDescription())
                            .totalFrequency(logged != null ? logged.totalFrequency() : 0L)
                            .totalPenalty(logged != null ? logged.totalPenalty() : 0L)
                            .build();
                })
                .sorted(legacyOrder)
                .toList();
    }

    /**
     * {@code D6}. Guard {@code ADMIN} — một cổng {@code isAtLeast(ADMIN)}, nên OWNER gỡ được
     * ({@code P4-19}: hệ cũ chặn nhầm OWNER bằng một lớp kiểm thứ hai so chuỗi
     * {@code workspaceRole !== 'ADMIN'}).
     *
     * <p><b>{@code @Transactional} bắt buộc, không phải trang trí</b>: adapter phía {@code payroll}
     * khai {@code Propagation.MANDATORY} và sẽ ném nếu method này chạy ngoài transaction — vì luật
     * P7 F1 vế (b) chỉ đứng vững khi lệnh xoá còn rollback được.
     */
    @Override
    @Transactional
    public void removeErrorLog(String callerUserId, String workspaceId, String errorLogId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Xoá nhật ký lỗi là một đường GHI: khoá ghi (GRACE) đứng cạnh gate tính năng.
        entitlementsService.assertWriteAllowed(requireAnalyticsFeature(workspaceId));

        if (!errorLogAnalyticsQuery.deleteErrorLog(workspaceId, errorLogId)) {
            throw new AppException(ErrorCode.ERROR_LOG_NOT_FOUND);
        }

        // P7 F1 — TRAN, không bọc. Cả hai vế của luật (javadoc AuditLogService) đúng ở đây:
        // (a) xoá CUNG một hàng ErrorLog; bảng không có cột đánh dấu nào, nên khi dòng audit mất thì
        //     không còn gì trong dữ liệu nói rằng lỗi này từng được ghi rồi bị gỡ — điểm phạt của
        //     người đó tụt xuống và không ai giải thích được vì sao. Đúng vế phân biệt
        //     `payroll.payment_reverted` (TRAN) với `crm.share_link_revoked` (BOC).
        // (b) method này CO @Transactional và lệnh xoá chưa commit, nên ném thật sự rollback được.
        //
        // profileId: resolve qua Workspace.profileId, và nhánh null truyền null rồi đi tiếp — KHONG
        // ném (P7-8: một dòng audit thiếu ngữ cảnh vẫn hơn một hành động nghiệp vụ bị rollback).
        String profileId = workspaceRepository.findById(workspaceId)
                .map(Workspace::getProfileId)
                .orElse(null);
        auditLogService.record(workspaceId, profileId, callerUserId,
                "analytics.error_log_removed", "ErrorLog", errorLogId);
    }

    /**
     * {@code E1}/{@code E3}. Guard hai nhánh, xem {@link #verifyAdminOrSelf}.
     *
     * <p>Hai lượt đọc riêng biệt, KHÔNG gộp: số task đến từ {@code task}, điểm phạt đến từ
     * {@code ErrorLog} qua port — hai module, không có câu query nào nối được chúng, và cũng không
     * nên có.
     */
    @Override
    @Transactional(readOnly = true)
    public UserPerformanceResponse getUserPerformanceScore(String callerUserId, String workspaceId,
                                                            String targetUserId) {
        verifyAdminOrSelf(callerUserId, workspaceId, targetUserId);

        // `ANALYTICS_COMPLETED_STATUSES`, KHÔNG `SALARY_COMPLETED` — mượn tập của bảng thưởng ở đây
        // sẽ làm rơi mọi task đang ở `Revision` khỏi con số người dùng nhìn thấy (`P4-12`).
        long taskCount = taskRepository.countByWorkspaceIdAndAssigneeIdAndStatusIn(
                workspaceId, targetUserId, TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES);

        return UserPerformanceResponse.builder()
                .taskCount(taskCount)
                .totalPenalty(errorLogAnalyticsQuery.sumPenaltyForUser(workspaceId, targetUserId))
                .build();
    }

    /**
     * {@code E1}. Guard hai nhánh, xem {@link #verifyAdminOrSelf}.
     *
     * <p><b>Nối tên ở ĐÂY, không ở port.</b> Hệ cũ dùng một {@code include} lồng bốn tầng
     * ({@code task.client.name}, {@code task.project.name}, {@code error.code},
     * {@code detectedBy.nickname}); bản port không thể làm thế trong {@code payroll} vì
     * {@code ErrorDictionary} là bảng của module này. Cách thay thế: port trả hàng thô, rồi năm lượt
     * đọc theo NHÚM id ở đây — không có {@code N+1} nào, mỗi bảng đúng một round-trip.
     */
    @Override
    @Transactional(readOnly = true)
    public List<StaffErrorTaskResponse> getStaffErrorLogsDetail(String callerUserId, String workspaceId,
                                                                 String targetUserId) {
        verifyAdminOrSelf(callerUserId, workspaceId, targetUserId);

        List<ErrorLogAnalyticsQuery.ErrorLogRow> rows =
                errorLogAnalyticsQuery.findLogsForUser(workspaceId, targetUserId);
        if (rows.isEmpty()) {
            return List.of();
        }

        // ⚠️ `findAllById`, KHÔNG `findByIsActiveTrue`: hệ cũ ở màn này đọc mục từ điển qua quan hệ
        // `error` của chính dòng lỗi, không lọc `isActive` — nên một lỗi thuộc mã đã tắt VẪN hiện đủ
        // mã và mô tả ở đây, dù nó biến mất khỏi màn `error-details` của Giai đoạn D. Đó là mặt thứ
        // hai của `P4-21`, và nó nói rằng bộ lọc `isActive` là luật của MÀN HÌNH kia, không phải luật
        // của dữ liệu.
        Map<String, ErrorDictionary> dictionaryById = errorDictionaryRepository
                .findAllById(rows.stream().map(ErrorLogAnalyticsQuery.ErrorLogRow::errorId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(ErrorDictionary::getId, Function.identity()));

        Map<String, User> detectedByUserId = userRepository
                .findAllById(rows.stream().map(ErrorLogAnalyticsQuery.ErrorLogRow::detectedById).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(User::getId, Function.identity()));

        // Lọc `workspaceId` ở lượt đọc Task này là lá chắn tenant THỨ HAI của endpoint (lá chắn thứ
        // nhất nằm trong câu query của port). Hệ cũ có một dòng `if (!log.task) continue` mà ở HỆ CŨ
        // là code chết — FK `ErrorLog_taskId_fkey` là `ON DELETE CASCADE`, nên một dòng lỗi không thể
        // sống lâu hơn task của nó. Ở bản port dòng tương đương KHÔNG chết: nó bỏ qua mọi dòng lỗi có
        // `taskId` không thuộc workspace này, tức một bất nhất dữ liệu không thể rò ra ngoài.
        Map<String, TaskRepository.TaskRefProjection> taskById = taskRepository
                .findByWorkspaceIdAndIdIn(workspaceId,
                        rows.stream().map(ErrorLogAnalyticsQuery.ErrorLogRow::taskId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(TaskRepository.TaskRefProjection::getId, Function.identity()));

        Set<Integer> clientIds = taskById.values().stream()
                .map(TaskRepository.TaskRefProjection::getClientId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Integer, String> clientNameById = clientIds.isEmpty() ? Map.of()
                : clientRepository.findByIdIn(clientIds).stream()
                        .collect(Collectors.toMap(ClientRepository.IdNameProjection::getId,
                                ClientRepository.IdNameProjection::getName));

        Set<Integer> projectIds = taskById.values().stream()
                .map(TaskRepository.TaskRefProjection::getProjectId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Integer, String> projectNameById = projectIds.isEmpty() ? Map.of()
                : projectRepository.findByIdIn(projectIds).stream()
                        .collect(Collectors.toMap(ProjectRepository.IdNameProjection::getId,
                                ProjectRepository.IdNameProjection::getName));

        // `LinkedHashMap` là phần THUỘC VỀ HỢP ĐỒNG, không phải tuỳ chọn: thứ tự nhóm chính là thứ tự
        // task xuất hiện lần đầu trong danh sách đã sắp `createdAt` giảm dần — tức task có lỗi mới
        // nhất đứng đầu. Đổi sang `HashMap` là làm thứ tự màn hình thành ngẫu nhiên mà không test nào
        // ở tầng dưới đỏ.
        Map<String, StaffErrorTaskResponse> byTaskId = new LinkedHashMap<>();
        for (ErrorLogAnalyticsQuery.ErrorLogRow row : rows) {
            TaskRepository.TaskRefProjection task = taskById.get(row.taskId());
            if (task == null) {
                continue;
            }

            StaffErrorTaskResponse group = byTaskId.computeIfAbsent(row.taskId(), id ->
                    StaffErrorTaskResponse.builder()
                            .taskId(id)
                            .taskTitle(task.getTitle())
                            .clientName(task.getClientId() == null ? null : clientNameById.get(task.getClientId()))
                            .projectName(task.getProjectId() == null ? null : projectNameById.get(task.getProjectId()))
                            // Hàng ĐẦU TIÊN của nhóm là hàng mới nhất (danh sách đã sắp giảm dần).
                            .latestErrorAt(row.createdAt())
                            .totalPenalty(0L)
                            .errors(new ArrayList<>())
                            .build());

            group.setTotalPenalty(group.getTotalPenalty() + row.penalty());

            ErrorDictionary dictionaryEntry = dictionaryById.get(row.errorId());
            User detectedBy = detectedByUserId.get(row.detectedById());
            group.getErrors().add(StaffErrorTaskResponse.StaffErrorEntry.builder()
                    .id(row.errorLogId())
                    .errorCode(dictionaryEntry == null ? null : dictionaryEntry.getCode())
                    .errorDescription(dictionaryEntry == null ? null : dictionaryEntry.getDescription())
                    .frequency(row.frequency())
                    .penalty(row.penalty())
                    .detectedBy(detectedBy == null ? "Hệ thống"
                            : UserDisplayName.nicknameFirstOrSystem(detectedBy.getNickname(), detectedBy.getUsername()))
                    .createdAt(row.createdAt())
                    .build());
        }

        return List.copyOf(byTaskId.values());
    }

    /**
     * {@code E2} — guard chung của cả ba hành động drill-down (msg#31): <b>ADMIN của workspace HOẶC
     * chính người đó</b>.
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
    private void verifyAdminOrSelf(String callerUserId, String workspaceId, String targetUserId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        if (!callerUserId.equals(targetUserId)) {
            workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        }
        requireAnalyticsFeature(workspaceId);
    }

    /**
     * AF A2.1 (OPEN_ITEMS N44 (1)): KPI/phân tích là tính năng Agency+ (bảng giá bán cho Agency), nhưng trước bản vá chỉ
     * {@code AnalyticsCallerGuard.callerIsClient} (Tracking/Presence) gọi {@code requireFeature} — 5 endpoint của
     * {@code AnalyticsController} mở cho Studio. Đứng SAU verifyAccess: người ngoài workspace nhận lỗi quyền, không phải
     * trạng thái gói của người khác. @return profileId của workspace, cho gate ghi đứng cạnh.
     */
    private String requireAnalyticsFeature(String workspaceId) {
        String profileId = workspaceRepository.findById(workspaceId)
                .map(xyz.hustlytasker.tenant.entity.Workspace::getProfileId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        entitlementsService.requireFeature(profileId, "ANALYTICS");
        return profileId;
    }
}
