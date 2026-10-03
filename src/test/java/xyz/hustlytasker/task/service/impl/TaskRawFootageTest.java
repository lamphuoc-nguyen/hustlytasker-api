package xyz.hustlytasker.task.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.task.dto.request.SaveHookGraphRequest;
import xyz.hustlytasker.task.dto.response.TaskRawFootageResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskRawFootage;
import xyz.hustlytasker.task.rank.MonthlyRankQuery;
import xyz.hustlytasker.task.repository.TaskRawFootageRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B3 — lưu Multi-Hook Map thủ công (`saveHookGraph`). Dùng {@link ObjectMapper} THẬT (Jackson 3,
 * `tools.jackson.databind`) chứ không mock — mục tiêu của bộ test này chính là chứng minh
 * serialize/deserialize round-trip đúng (A9), mock nó sẽ làm mất hết ý nghĩa của test.
 *
 * <p>Đây KHÔNG thay thế test round-trip qua Postgres jsonb thật mà A9 yêu cầu (xem
 * {@code TaskRawFootageIntegrationTest}, cần Testcontainers/Docker) — bộ này chỉ chứng minh tầng
 * service (validate + serialize + upsert), không chứng minh cột jsonb đọc/ghi đúng ở DB thật.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskRawFootageTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String TASK_ID = "task-1";

    @Mock private TaskRepository taskRepository;

    @Mock private xyz.hustlytasker.common.fx.FxRateService fxRateService;
    @Mock private UserRepository userRepository;
    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private ClientRepository clientRepository;
    @Mock private NotificationRepository notificationRepository;
    /** F12 Giai đoạn C: TaskServiceImpl gửi thư qua cổng gác preference, không gọi EmailService thẳng. */
    @Mock private NotificationEmailGate notificationEmailGate;
    @Mock private EmailService emailService;
    @Mock private RateLimitService rateLimitService;
    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private MonthlyRankQuery monthlyRankQuery;
    @Mock private TaskTransitionGuard taskTransitionGuard;
    @Mock private TaskRawFootageRepository taskRawFootageRepository;

    // @Spy chứ không phải field thường: @InjectMocks chỉ inject field mang @Mock/@Spy. Vẫn là
    // ObjectMapper THẬT (không stub method nào) — spy chỉ để Mockito wiring nhận diện được nó.
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    // F17 F: TaskServiceImpl giờ gọi EntitlementsService trên MỌI đường ghi — thiếu mock này thì @InjectMocks để field null và NPE.
    @Mock private xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    // Spec v2 §14: mọi đường đổi status của TaskServiceImpl ghi lịch sử qua recorder — thiếu mock này thì @InjectMocks để field null và NPE.
    @Mock private xyz.hustlytasker.task.util.TaskStatusRecorder taskStatusRecorder;

    @InjectMocks
    private TaskServiceImpl taskService;

    @BeforeEach
    void setUp() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().name("Tháng 8/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(
                Task.builder().id(TASK_ID).workspaceId(WORKSPACE_ID).build()));
        when(taskRawFootageRepository.save(any(TaskRawFootage.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private SaveHookGraphRequest requestWith(Map<String, Object> manualGraph) {
        return SaveHookGraphRequest.builder().manualGraph(manualGraph).sourceFolderUrl("https://drive/folder").build();
    }

    @Test
    void nullManualGraphIsRejected() {
        AppException ex = assertThrows(AppException.class,
                () -> taskService.saveRawFootage(ADMIN_ID, TASK_ID, requestWith(null)));
        assertEquals(ErrorCode.TASK_RAW_FOOTAGE_INVALID, ex.getErrorCode());
        verify(taskRawFootageRepository, never()).save(any());
    }

    @Test
    void emptyManualGraphIsRejected() {
        AppException ex = assertThrows(AppException.class,
                () -> taskService.saveRawFootage(ADMIN_ID, TASK_ID, requestWith(Map.of())));
        assertEquals(ErrorCode.TASK_RAW_FOOTAGE_INVALID, ex.getErrorCode());
    }

    @Test
    void nestedGraphSurvivesTheServiceLayerRoundTrip() {
        when(taskRawFootageRepository.findByTaskId(TASK_ID)).thenReturn(Optional.empty());

        Map<String, Object> graph = Map.of(
                "nodes", java.util.List.of(
                        Map.of("id", "n1", "type", "hook", "meta", Map.of("depth", 2, "tags", java.util.List.of("a", "b"))),
                        Map.of("id", "n2", "type", "body")),
                "edges", java.util.List.of(Map.of("from", "n1", "to", "n2")));

        TaskRawFootageResponse response = taskService.saveRawFootage(ADMIN_ID, TASK_ID, requestWith(graph));

        assertEquals(graph, response.getManualGraph(), "JSON lồng nhau phải round-trip nguyên vẹn qua serialize/deserialize");
    }

    @Test
    void firstCallWithNoExistingRowInserts() {
        when(taskRawFootageRepository.findByTaskId(TASK_ID)).thenReturn(Optional.empty());

        taskService.saveRawFootage(ADMIN_ID, TASK_ID, requestWith(Map.of("a", 1)));

        ArgumentCaptor<TaskRawFootage> saved = ArgumentCaptor.forClass(TaskRawFootage.class);
        verify(taskRawFootageRepository).save(saved.capture());
        assertEquals(TASK_ID, saved.getValue().getTaskId());
    }

    @Test
    void secondCallUpsertsIntoTheSameRowInsteadOfInsertingAnother() {
        // Quan hệ 1-1: gọi lần 2 với manualGraph khác phải GHI ĐÈ, không tạo row thứ hai.
        TaskRawFootage existing = TaskRawFootage.builder()
                .id("rf-1").taskId(TASK_ID).manualGraph("{\"old\":true}").sourceFolderUrl("https://old").build();
        when(taskRawFootageRepository.findByTaskId(TASK_ID)).thenReturn(Optional.of(existing));

        TaskRawFootageResponse response = taskService.saveRawFootage(ADMIN_ID, TASK_ID, requestWith(Map.of("new", true)));

        assertEquals("rf-1", response.getId(), "phải sửa ĐÚNG row cũ (cùng id), không tạo mới");
        assertEquals(Map.of("new", true), response.getManualGraph());
    }

    @Test
    void providingANewSourceFolderUrlOnUpdateOverwritesIt() {
        TaskRawFootage existing = TaskRawFootage.builder()
                .id("rf-1").taskId(TASK_ID).manualGraph("{\"old\":true}").sourceFolderUrl("https://old").build();
        when(taskRawFootageRepository.findByTaskId(TASK_ID)).thenReturn(Optional.of(existing));

        TaskRawFootageResponse response = taskService.saveRawFootage(ADMIN_ID, TASK_ID,
                requestWith(Map.of("new", true))); // requestWith() luôn set sourceFolderUrl = "https://drive/folder"

        assertEquals("https://drive/folder", response.getSourceFolderUrl(),
                "sourceFolderUrl mới PHẢI ghi đè giá trị cũ khi request có cung cấp");
    }

    @Test
    void notProvidingSourceFolderUrlOnUpdateKeepsTheExistingOne() {
        TaskRawFootage existing = TaskRawFootage.builder()
                .id("rf-1").taskId(TASK_ID).manualGraph("{\"old\":true}").sourceFolderUrl("https://old").build();
        when(taskRawFootageRepository.findByTaskId(TASK_ID)).thenReturn(Optional.of(existing));

        SaveHookGraphRequest request = SaveHookGraphRequest.builder().manualGraph(Map.of("new", true)).build(); // sourceFolderUrl = null

        TaskRawFootageResponse response = taskService.saveRawFootage(ADMIN_ID, TASK_ID, request);

        assertEquals("https://old", response.getSourceFolderUrl());
    }

    @Test
    void aRaceOnFirstInsertIsResolvedByRereadingAndUpdating() {
        // 2 request đầu tiên cùng thấy findByTaskId rỗng, cùng insert — 1 trong 2 vi phạm unique index.
        when(taskRawFootageRepository.findByTaskId(TASK_ID))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(TaskRawFootage.builder().id("rf-1").taskId(TASK_ID).manualGraph("{}").build()));
        when(taskRawFootageRepository.save(org.mockito.ArgumentMatchers.argThat(rf -> rf.getId() == null)))
                .thenThrow(new DataIntegrityViolationException("unique violation"));

        TaskRawFootageResponse response = taskService.saveRawFootage(ADMIN_ID, TASK_ID, requestWith(Map.of("won", "race")));

        assertEquals("rf-1", response.getId(), "thua race phải fallback sang update, không để lộ 500");
    }

    @Test
    void aMemberCannotSaveRawFootage() {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("editor-1", WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId("editor-1").workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));

        AppException ex = assertThrows(AppException.class,
                () -> taskService.saveRawFootage("editor-1", TASK_ID, requestWith(Map.of("a", 1))));

        assertEquals(ErrorCode.TASK_ACCESS_DENIED, ex.getErrorCode());
    }

    @Test
    void anOutsiderGetsTheSameAnswerAsForAMissingTask() {
        // G3: task có thật của workspace khác phải không phân biệt được với taskId bịa.
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("outsider", WORKSPACE_ID)).thenReturn(Optional.empty());
        AppException outsider = assertThrows(AppException.class,
                () -> taskService.saveRawFootage("outsider", TASK_ID, requestWith(Map.of("a", 1))));

        when(taskRepository.findById("does-not-exist")).thenReturn(Optional.empty());
        AppException missing = assertThrows(AppException.class,
                () -> taskService.saveRawFootage("outsider", "does-not-exist", requestWith(Map.of("a", 1))));

        assertEquals(ErrorCode.TASK_NOT_FOUND, outsider.getErrorCode());
        assertEquals(missing.getErrorCode(), outsider.getErrorCode());
    }
}
