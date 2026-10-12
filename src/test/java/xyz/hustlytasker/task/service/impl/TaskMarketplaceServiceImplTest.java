package xyz.hustlytasker.task.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.MonthlyRankQuery;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskAdminNotifier;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F05 Giai đoạn C/D/E (pure Mockito — không cần Docker/Testcontainers, khác các *IntegrationTest
 * dùng MockMvc/Postgres thật). Trọng tâm: A2 (4 điều kiện CAS claim), A3 (thông báo mọi ADMIN/OWNER
 * khi assignedById=null), A5 (chỉ claimSource=MARKET được return), A8 (Rank D guard trên claim), A9
 * (Clock tiêm được cho cửa sổ 10 phút — Clock.fixed thay Thread.sleep).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskMarketplaceServiceImplTest {

    @Mock private EntitlementsService entitlementsService; // AF A2: khoá ghi/gate tính năng theo gói
    @Mock private xyz.hustlytasker.task.util.TaskStatusRecorder taskStatusRecorder; // Spec v2 §14: claim/return ghi lịch sử status

    private static final String WORKSPACE_ID = "ws-1";
    private static final String TASK_ID = "task-1";
    private static final String EDITOR_ID = "editor-1";
    private static final String ADMIN_ID = "admin-1";
    private static final LocalDateTime FIXED_NOW = LocalDateTime.of(2026, 8, 21, 12, 0, 0);

    @Mock private TaskRepository taskRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private MonthlyRankQuery monthlyRankQuery;
    @Mock private RateLimitService rateLimitService;
    @Mock private TaskAccessGuard taskAccessGuard;
    @Mock private TaskAdminNotifier taskAdminNotifier;

    private Clock clock;

    private TaskMarketplaceServiceImpl service;

    @BeforeEach
    void setUp() {
        clock = Clock.fixed(FIXED_NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        service = new TaskMarketplaceServiceImpl(taskRepository, workspaceMemberRepository, monthlyRankQuery,
                rateLimitService, taskAccessGuard, taskAdminNotifier, clock, entitlementsService, taskStatusRecorder);

        when(rateLimitService.isTaskClaimAllowed(anyString())).thenReturn(true);
        when(monthlyRankQuery.latestRankFor(anyString(), anyString()))
                .thenReturn(null);
    }

    private Workspace openWorkspace() {
        return Workspace.builder().id(WORKSPACE_ID).name("Tháng 8/2026").profileId("p-1")
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build();
    }

    private Task waitingTask() {
        return Task.builder().id(TASK_ID).title("Video A").workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(3).build();
    }

    private TaskAccessGuard.TaskContext ctx(Task task, WorkspaceRole role) {
        return new TaskAccessGuard.TaskContext(task, role, role != WorkspaceRole.MEMBER);
    }

    // ---- D1 claimTask ----

    @Test
    void claimingAWaitingTaskSucceedsAndAssignsCallerAsSelfWithNoAssignedBy() {
        Task task = waitingTask();
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());
        when(taskRepository.casClaim(eq(TASK_ID), eq(EDITOR_ID), eq(TaskStatusCatalog.ASSIGNED),
                eq(ClaimSource.MARKET), eq(FIXED_NOW), eq(3), eq(TaskStatusCatalog.WAITING_FOR_ASSIGN)))
                .thenReturn(1);
        Task claimed = Task.builder().id(TASK_ID).title("Video A").workspaceId(WORKSPACE_ID)
                .assigneeId(EDITOR_ID).status(TaskStatusCatalog.ASSIGNED).claimSource(ClaimSource.MARKET)
                .claimedAt(FIXED_NOW).assignedById(null).isArchived(false).version(4).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(claimed));

        TaskResponse response = service.claimTask(EDITOR_ID, TASK_ID, 3);

        assertEquals(EDITOR_ID, response.getAssigneeId());
        assertNull(response.getAssignedById(), "A3: tự claim không có assignedById — không phải tự giao cho mình");
        assertEquals(ClaimSource.MARKET, response.getClaimSource());

        // A3: assignedById null ⇒ báo cho mọi ADMIN/OWNER thay vì im lặng bỏ qua (đúng lỗ hổng F04-7). QA VQ-16: through the
        // manager rule, with the task as it is after the claim (a picked Manager would come first; none here ⇒ the admins).
        verify(taskAdminNotifier).notifyManagers(eq(claimed), eq(NotificationType.TASK_CLAIMED), anyString(), anyString(), eq(EDITOR_ID));

        // Spec v2 §14: Đang đợi giao -> Nhận task, one MARKETPLACE row by the editor who claimed it.
        ArgumentCaptor<xyz.hustlytasker.task.util.TaskStatusChange> row =
                ArgumentCaptor.forClass(xyz.hustlytasker.task.util.TaskStatusChange.class);
        verify(taskStatusRecorder).changed(row.capture());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, row.getValue().from());
        assertEquals(TaskStatusCatalog.ASSIGNED, row.getValue().to());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger.MARKETPLACE, row.getValue().trigger());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType.USER, row.getValue().actorType());
        assertEquals(EDITOR_ID, row.getValue().actorUserId());
    }

    @Test
    void claimSucceeding_callerBecomesOwner_framePasswordIsVisible() {
        Task task = waitingTask();
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());
        when(taskRepository.casClaim(anyString(), anyString(), anyString(), any(), any(), anyInt(), anyString())).thenReturn(1);
        Task claimed = Task.builder().id(TASK_ID).title("Video A").workspaceId(WORKSPACE_ID)
                .assigneeId(EDITOR_ID).status(TaskStatusCatalog.ASSIGNED).claimSource(ClaimSource.MARKET)
                .claimedAt(FIXED_NOW).isArchived(false).version(4)
                .framePassword("secret-pass").frameUsername("frame-user").build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(claimed));

        TaskResponse response = service.claimTask(EDITOR_ID, TASK_ID, 3);

        // D2: claim xong caller LÀ assignee ⇒ isOwner=true ⇒ TaskFieldMasker không che framePassword.
        assertEquals("secret-pass", response.getFramePassword());
        assertEquals("frame-user", response.getFrameUsername());
    }

    @Test
    void claimIsRejectedWhenRateLimitExceeded() {
        when(rateLimitService.isTaskClaimAllowed(EDITOR_ID)).thenReturn(false);

        AppException ex = assertThrows(AppException.class, () -> service.claimTask(EDITOR_ID, TASK_ID, 3));

        assertEquals(ErrorCode.TOO_MANY_REQUESTS, ex.getErrorCode());
        verifyNoInteractions(taskAccessGuard);
    }

    @Test
    void claimIsRejectedWhenMarketplaceIsClosed() {
        Task task = waitingTask();
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        Workspace closed = openWorkspace();
        closed.setMarketplaceOpen(false);
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(closed);

        AppException ex = assertThrows(AppException.class, () -> service.claimTask(EDITOR_ID, TASK_ID, 3));

        assertEquals(ErrorCode.TASK_MARKETPLACE_CLOSED, ex.getErrorCode());
        verify(taskRepository, never()).casClaim(anyString(), anyString(), anyString(), any(), any(), anyInt(), anyString());
    }

    /**
     * A8: lỗ hổng diagram không hề nhắc — editor bị Rank D (thẻ đỏ) không được lách án phạt bằng cách
     * tự claim từ phiên chợ, đúng guard mà C1 (assignTask, F04) đã có.
     */
    @Test
    void claimIsBlockedForRankDAssignee() {
        Task task = waitingTask();
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());
        when(monthlyRankQuery.latestRankFor(EDITOR_ID, WORKSPACE_ID))
                .thenReturn("D");

        AppException ex = assertThrows(AppException.class, () -> service.claimTask(EDITOR_ID, TASK_ID, 3));

        assertEquals(ErrorCode.TASK_ASSIGNEE_RANK_BLOCKED, ex.getErrorCode());
        verify(taskRepository, never()).casClaim(anyString(), anyString(), anyString(), any(), any(), anyInt(), anyString());
    }

    /**
     * A2: CAS trả 0 row (đã có người khác nhận / đã huỷ / status lệch / version cũ) ⇒ 1 lỗi umbrella
     * duy nhất, đúng khối alt gốc của diagram (message #32).
     */
    @Test
    void claimFailsWithAlreadyClaimedWhenCasReturnsZeroRows() {
        Task task = waitingTask();
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());
        when(taskRepository.casClaim(anyString(), anyString(), anyString(), any(), any(), anyInt(), anyString())).thenReturn(0);

        AppException ex = assertThrows(AppException.class, () -> service.claimTask(EDITOR_ID, TASK_ID, 3));

        assertEquals(ErrorCode.TASK_ALREADY_CLAIMED, ex.getErrorCode());
    }

    @Test
    void claimCasCallCarriesAllFourConditionsAndNullAssignedById() {
        Task task = waitingTask();
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());
        when(taskRepository.casClaim(anyString(), anyString(), anyString(), any(), any(), anyInt(), anyString())).thenReturn(1);
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));

        service.claimTask(EDITOR_ID, TASK_ID, 3);

        ArgumentCaptor<String> expectedStatus = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casClaim(eq(TASK_ID), eq(EDITOR_ID), eq(TaskStatusCatalog.ASSIGNED),
                eq(ClaimSource.MARKET), eq(FIXED_NOW), eq(3), expectedStatus.capture());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, expectedStatus.getValue(),
                "A2: CAS phải khoá cả status nguồn — thiếu điều kiện này thì task lệch status vẫn claim được");
    }

    // ---- C1 getMarketplaceTasks ----

    @Test
    void listReturnsEmptyPageWhenMarketplaceIsClosed_notAnError() {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));
        Workspace closed = openWorkspace();
        closed.setMarketplaceOpen(false);
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(closed);

        Page<TaskListItemResponse> page = service.getMarketplaceTasks(EDITOR_ID, WORKSPACE_ID, PageRequest.of(0, 20));

        assertTrue(page.isEmpty());
        verify(taskRepository, never()).findMarketplaceTasks(anyString(), anyString(), any());
    }

    @Test
    void listMasksJobPriceForNonAdminMember() {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());
        Task task = waitingTask();
        task.setJobPriceUSD(new java.math.BigDecimal("50"));
        Pageable pageable = PageRequest.of(0, 20);
        when(taskRepository.findMarketplaceTasks(WORKSPACE_ID, TaskStatusCatalog.WAITING_FOR_ASSIGN, pageable))
                .thenReturn(new PageImpl<>(List.of(task), pageable, 1));

        Page<TaskListItemResponse> page = service.getMarketplaceTasks(EDITOR_ID, WORKSPACE_ID, pageable);

        assertEquals(1, page.getContent().size());
        assertNull(page.getContent().get(0).getJobPriceUSD(), "C2: MEMBER không phải admin không được thấy jobPriceUSD");
    }

    @Test
    void listRejectsNonMember() {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("outsider", WORKSPACE_ID)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> service.getMarketplaceTasks("outsider", WORKSPACE_ID, PageRequest.of(0, 20)));

        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
    }

    // ---- E1 returnTask ----

    private Task claimedFromMarket(LocalDateTime claimedAt) {
        return Task.builder().id(TASK_ID).title("Video A").workspaceId(WORKSPACE_ID)
                .assigneeId(EDITOR_ID).status(TaskStatusCatalog.ASSIGNED)
                .claimSource(ClaimSource.MARKET).claimedAt(claimedAt)
                .isArchived(false).version(5).build();
    }

    @Test
    void returningWithinTheTenMinuteWindowSucceeds() {
        Task task = claimedFromMarket(FIXED_NOW.minusMinutes(9).minusSeconds(59));
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());
        when(taskRepository.casReturn(eq(TASK_ID), eq(TaskStatusCatalog.WAITING_FOR_ASSIGN),
                eq(ClaimSource.ADMIN), eq(EDITOR_ID), eq(TaskStatusCatalog.ASSIGNED), eq(5))).thenReturn(1);
        Task returned = Task.builder().id(TASK_ID).title("Video A").workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).claimSource(ClaimSource.ADMIN)
                .isArchived(false).version(6).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(returned));

        TaskResponse response = service.returnTask(EDITOR_ID, TASK_ID, 5);

        assertNull(response.getAssigneeId());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, response.getStatus());
        verify(taskAdminNotifier).notifyManagers(eq(returned), eq(NotificationType.TASK_RETURNED), anyString(), anyString(), eq(EDITOR_ID));

        // Spec v2 §14: Nhận task -> Đang đợi giao is a status move too — one MARKETPLACE row, the editor as actor.
        ArgumentCaptor<xyz.hustlytasker.task.util.TaskStatusChange> row =
                ArgumentCaptor.forClass(xyz.hustlytasker.task.util.TaskStatusChange.class);
        verify(taskStatusRecorder).changed(row.capture());
        assertEquals(TaskStatusCatalog.ASSIGNED, row.getValue().from());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, row.getValue().to());
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger.MARKETPLACE, row.getValue().trigger());
        assertEquals(EDITOR_ID, row.getValue().actorUserId());
    }

    @Test
    void returningAfterTenMinutesIsRejected() {
        Task task = claimedFromMarket(FIXED_NOW.minusMinutes(10).minusSeconds(1));
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());

        AppException ex = assertThrows(AppException.class, () -> service.returnTask(EDITOR_ID, TASK_ID, 5));

        assertEquals(ErrorCode.TASK_RETURN_WINDOW_EXPIRED, ex.getErrorCode());
        verify(taskRepository, never()).casReturn(anyString(), anyString(), any(), anyString(), anyString(), anyInt());
    }

    /**
     * A5: task do admin giao qua C1 (claimSource=ADMIN) vẫn có claimedAt (C1 luôn set), nhưng KHÔNG
     * được trả về phiên chợ dù còn trong 10 phút — chỉ nhờ admin thu hồi qua C2 (unassign).
     */
    @Test
    void returningATaskAssignedByAdminIsRejectedEvenWithinWindow() {
        Task task = Task.builder().id(TASK_ID).title("Video A").workspaceId(WORKSPACE_ID)
                .assigneeId(EDITOR_ID).status(TaskStatusCatalog.ASSIGNED)
                .claimSource(ClaimSource.ADMIN).claimedAt(FIXED_NOW.minusMinutes(5))
                .isArchived(false).version(5).build();
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());

        AppException ex = assertThrows(AppException.class, () -> service.returnTask(EDITOR_ID, TASK_ID, 5));

        assertEquals(ErrorCode.TASK_RETURN_NOT_ALLOWED, ex.getErrorCode());
        verify(taskRepository, never()).casReturn(anyString(), anyString(), any(), anyString(), anyString(), anyInt());
    }

    @Test
    void returningATaskNotAssignedToCallerIsRejected() {
        Task task = claimedFromMarket(FIXED_NOW.minusMinutes(1));
        task.setAssigneeId("someone-else");
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());

        AppException ex = assertThrows(AppException.class, () -> service.returnTask(EDITOR_ID, TASK_ID, 5));

        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, ex.getErrorCode());
    }

    @Test
    void returnStaleVersionIsRejected() {
        Task task = claimedFromMarket(FIXED_NOW.minusMinutes(1));
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());
        when(taskRepository.casReturn(anyString(), anyString(), any(), anyString(), anyString(), anyInt())).thenReturn(0);

        AppException ex = assertThrows(AppException.class, () -> service.returnTask(EDITOR_ID, TASK_ID, 5));

        assertEquals(ErrorCode.TASK_VERSION_CONFLICT, ex.getErrorCode());
    }

    /**
     * Guard trạng thái (bổ sung sau review 2026-08-21): task bị admin huỷ xen giữa cửa sổ 10 phút vẫn
     * giữ nguyên assigneeId/claimSource/claimedAt (casUpdateStatus không đụng 3 cột đó) nên 3 guard cũ
     * của E1 đều pass — chỉ isArchived mới chặn được. Xem 2 kịch bản đầy đủ ở comment casReturn.
     */
    @Test
    void returningAnArchivedTaskIsRejectedEvenWithinWindowAndOwnedByCaller() {
        Task task = claimedFromMarket(FIXED_NOW.minusMinutes(1));
        task.setIsArchived(true);
        task.setStatus(TaskStatusCatalog.CANCELLED);
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());

        AppException ex = assertThrows(AppException.class, () -> service.returnTask(EDITOR_ID, TASK_ID, 5));

        assertEquals(ErrorCode.TASK_RETURN_STATE_INVALID, ex.getErrorCode());
        verify(taskRepository, never()).casReturn(anyString(), anyString(), any(), anyString(), anyString(), anyInt());
    }

    /**
     * Cùng guard, trục còn lại: editor tự đẩy status đi tiếp (bắt đầu/nộp bài) rồi mới bấm Hoàn task —
     * không có isArchived nào bật lên, chỉ status lệch khỏi "Nhận task" mới chặn được.
     */
    @Test
    void returningATaskAlreadyMovedPastAssignedIsRejected() {
        Task task = claimedFromMarket(FIXED_NOW.minusMinutes(1));
        task.setStatus(TaskStatusCatalog.IN_PROGRESS);
        when(taskAccessGuard.loadTaskForCaller(EDITOR_ID, TASK_ID, WorkspaceRole.MEMBER)).thenReturn(ctx(task, WorkspaceRole.MEMBER));
        when(taskAccessGuard.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(openWorkspace());

        AppException ex = assertThrows(AppException.class, () -> service.returnTask(EDITOR_ID, TASK_ID, 5));

        assertEquals(ErrorCode.TASK_RETURN_STATE_INVALID, ex.getErrorCode());
        verify(taskRepository, never()).casReturn(anyString(), anyString(), any(), anyString(), anyString(), anyInt());
    }
}
