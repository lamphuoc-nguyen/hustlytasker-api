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
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.availability.service.AvailabilityCheckerService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.task.dto.request.BulkTaskLinks;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.response.TaskBatchResultResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskResourceFormat;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA VQ-16 (catalogue [ADD-02], [ADD-11]) — one mapping for {@code POST /tasks} and every row of {@code POST /tasks/batch}:
 * the same request fields land in the same columns on both paths (the wizard used to lose the Manager everywhere, and notes
 * and links on a batch), the resource links are packed by the bulk route's own merge, the Delivery stays empty, a picked
 * Manager must be an active OWNER/ADMIN — else 1595, before anything is written — and nothing picked makes the creator the
 * Manager ([ADD-11] a).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskCreateMappingTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String PROFILE_ID = "p-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_ID = "editor-1";
    private static final String MANAGER_ID = "manager-1";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 11, 3, 18, 30);

    @Mock private TaskRepository taskRepository;
    @Mock private xyz.hustlytasker.common.fx.FxRateService fxRateService;
    @Mock private UserRepository userRepository;
    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private ClientRepository clientRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private NotificationEmailGate notificationEmailGate;
    @Mock private EmailService emailService;
    @Mock private RateLimitService rateLimitService;
    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private AvailabilityCheckerService availabilityCheckerService;
    @Mock private Clock clock;
    @Mock private xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    @Mock private xyz.hustlytasker.task.util.TaskDeadlineFlags taskDeadlineFlags;
    @Mock private TaskManagerResolver taskManagerResolver;
    // Payroll period round A: every create path asks it for the default period (null = none open).
    @Mock private xyz.hustlytasker.task.util.TaskPayrollPeriods taskPayrollPeriods;

    @org.mockito.Mock private xyz.hustlytasker.task.resource.TaskResourceService taskResources;
    @InjectMocks
    private TaskServiceImpl taskService;

    private final List<Task> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(rateLimitService.isTaskCreateAllowed(anyString())).thenReturn(true);
        when(rateLimitService.isTaskCreateAllowed(anyString(), anyInt())).thenReturn(true);
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(Workspace.builder().id(WORKSPACE_ID)
                .name("October").profileId(PROFILE_ID).status(WorkspaceStatus.ACTIVE).build()));
        when(clientRepository.findByIdAndProfileId(42, PROFILE_ID)).thenReturn(Optional.of(new Client()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));
        when(availabilityCheckerService.isAvailable(anyString(), anyString(), any())).thenReturn(true);
        when(clock.instant()).thenReturn(Instant.now());
        when(clock.getZone()).thenReturn(ZoneId.systemDefault());
        when(taskManagerResolver.canBeManager(MANAGER_ID, WORKSPACE_ID)).thenReturn(true);
        when(taskDeadlineFlags.apply(any())).thenAnswer(inv -> inv.getArgument(0));
        when(taskRepository.save(any())).thenAnswer(inv -> {
            Task t = inv.getArgument(0);
            t.setId("task-" + (saved.size() + 1));
            saved.add(t);
            return t;
        });
    }

    private static BulkTaskLinks links() {
        return BulkTaskLinks.builder()
                .linkRaw("https://raw.example.com/r1")
                .linkBroll("https://broll.example.com/b1")
                .submissionFolder("https://submit.example.com/s1")
                .referenceLink("https://ref.example.com/f1")
                .scriptLink("https://script.example.com/c1")
                .build();
    }

    /** Every field the wizard can send, each with its own value. */
    private static CreateTaskRequest single(String title) {
        return CreateTaskRequest.builder()
                .title(title).clientId(42).assigneeId(EDITOR_ID).managerId(MANAGER_ID).deadline(DEADLINE)
                .type("Long form").kind(TaskKind.MEDIA).jobPriceUSD(new BigDecimal("120")).wageVND(new BigDecimal("900000"))
                .exchangeRate(new BigDecimal("25000")).notesEn("<p>Cut to 30s</p>")
                .collectFilesLink("https://collect.example.com/k1").links(links())
                .build();
    }

    private static CreateTaskBatchRequest.Row row(String title) {
        return CreateTaskBatchRequest.Row.builder()
                .title(title).clientId(42).assigneeId(EDITOR_ID).managerId(MANAGER_ID).deadline(DEADLINE)
                .type("Long form").kind(TaskKind.MEDIA).jobPriceUSD(new BigDecimal("120")).wageVND(new BigDecimal("900000"))
                .exchangeRate(new BigDecimal("25000")).notesEn("<p>Cut to 30s</p>")
                .collectFilesLink("https://collect.example.com/k1").links(links())
                .build();
    }

    /** The columns a create writes, by name — compared across the two paths. */
    private static Map<String, Object> columns(Task t) {
        Map<String, Function<Task, Object>> read = new LinkedHashMap<>();
        read.put("clientId", Task::getClientId);
        read.put("assigneeId", Task::getAssigneeId);
        read.put("managerId", Task::getManagerId);
        read.put("assignedById", Task::getAssignedById);
        read.put("deadline", Task::getDeadline);
        read.put("type", Task::getType);
        read.put("kind", Task::getKind);
        read.put("status", Task::getStatus);
        read.put("value", Task::getValue);
        read.put("jobPriceUSD", Task::getJobPriceUSD);
        read.put("wageVND", Task::getWageVND);
        read.put("exchangeRate", Task::getExchangeRate);
        read.put("profitVND", Task::getProfitVND);
        read.put("clientCurrency", Task::getClientCurrency);
        read.put("clientPrice", Task::getClientPrice);
        read.put("editorCurrency", Task::getEditorCurrency);
        read.put("editorAmount", Task::getEditorAmount);
        read.put("resources", Task::getResources);
        read.put("references", Task::getReferences);
        read.put("notesVi", Task::getNotesVi);
        read.put("notesEn", Task::getNotesEn);
        read.put("fileLink", Task::getFileLink);
        read.put("productLink", Task::getProductLink);
        read.put("collectFilesLink", Task::getCollectFilesLink);
        read.put("submissionFolder", Task::getSubmissionFolder);
        read.put("workspaceId", Task::getWorkspaceId);
        read.put("profileId", Task::getProfileId);
        read.put("payrollPeriodId", Task::getPayrollPeriodId);
        read.put("claimSource", Task::getClaimSource);
        read.put("version", Task::getVersion);
        Map<String, Object> out = new LinkedHashMap<>();
        read.forEach((name, getter) -> out.put(name, getter.apply(t)));
        return out;
    }

    @Test
    void theSinglePathAndEveryBatchRowWriteTheSameColumns() {
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, single("One"));
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(row("Two"), row("Three"))).skipInvalid(false).build());

        assertEquals(3, saved.size());
        Map<String, Object> one = columns(saved.get(0));
        assertEquals(one, columns(saved.get(1)), "batch row 1 = the single task, column by column");
        assertEquals(one, columns(saved.get(2)), "batch row 2 = the single task, column by column");
        assertEquals(List.of("One", "Two", "Three"), saved.stream().map(Task::getTitle).toList());
    }

    @Test
    void everyWizardFieldLandsInItsColumn() {
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, single("  Hook test  "));

        Task t = saved.get(0);
        assertEquals("Hook test", t.getTitle());
        assertEquals(42, t.getClientId());
        assertEquals(EDITOR_ID, t.getAssigneeId());
        assertEquals(MANAGER_ID, t.getManagerId(), "the picked Manager — its own column");
        assertEquals(ADMIN_ID, t.getAssignedById(), "the assigner stays the creator: another thing than the Manager");
        assertEquals(TaskStatusCatalog.statusForAssignee(EDITOR_ID), t.getStatus());
        assertEquals(DEADLINE, t.getDeadline());
        assertEquals("Long form", t.getType());
        assertEquals(new BigDecimal("120"), t.getJobPriceUSD());
        assertEquals(new BigDecimal("900000"), t.getWageVND());
        assertEquals(new BigDecimal("900000"), t.getValue(), "value is the editor's pay");
        assertEquals("<p>Cut to 30s</p>", t.getNotesEn());
        assertEquals("https://collect.example.com/k1", t.getCollectFilesLink());

        TaskResourceFormat.ResourceLinks resources = TaskResourceFormat.parseResources(t.getResources());
        assertEquals("https://raw.example.com/r1", resources.linkRaw());
        assertEquals("https://broll.example.com/b1", resources.linkBroll());
        assertEquals("https://submit.example.com/s1", resources.submissionFolder(), "the wizard's Submission");
        TaskResourceFormat.ReferenceLinks references = TaskResourceFormat.parseReferences(t.getReferences());
        assertEquals("https://ref.example.com/f1", references.referenceLink());
        assertEquals("https://script.example.com/c1", references.scriptLink());

        // [ADD-02] (b): nothing the creator typed lands in a Delivery field.
        assertNull(t.getFileLink(), "Delivery folder empty at creation");
        assertNull(t.getProductLink(), "Delivery link empty at creation");
    }

    /** The packing is the bulk route's own (BulkTaskLinks.mergeInto*), not a copy of it. */
    @Test
    void theLinksArePackedExactlyAsTheBulkLinksRoutePacksThem() {
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, single("Packed"));

        Task t = saved.get(0);
        assertEquals(links().mergeIntoResources(null), t.getResources());
        assertEquals(links().mergeIntoReferences(null), t.getReferences());
        assertEquals("RAW: https://raw.example.com/r1 | BROLL: https://broll.example.com/b1 | SUBMISSION: "
                + "https://submit.example.com/s1", t.getResources());
        assertEquals("REF:https://ref.example.com/f1 | SCRIPT:https://script.example.com/c1", t.getReferences());
    }

    @Test
    void linksMergeOverAPackedStringSentAlongAndNoLinksKeepIt() {
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("A")
                .resources("RAW: https://old.example.com/raw | BROLL: https://old.example.com/broll | SUBMISSION: ")
                .links(BulkTaskLinks.builder().linkRaw("https://new.example.com/raw").build())
                .build());
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("B")
                .resources("https://legacy.example.com/raw").references("https://legacy.example.com/ref").build());
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("C")
                .links(BulkTaskLinks.builder().linkRaw("  ").scriptLink("").build()).build());

        TaskResourceFormat.ResourceLinks a = TaskResourceFormat.parseResources(saved.get(0).getResources());
        assertEquals("https://new.example.com/raw", a.linkRaw());
        assertEquals("https://old.example.com/broll", a.linkBroll(), "a subfield the links don't set is kept");
        assertEquals("https://legacy.example.com/raw", saved.get(1).getResources());
        assertEquals("https://legacy.example.com/ref", saved.get(1).getReferences());
        assertNull(saved.get(2).getResources(), "all-blank links are no links");
        assertNull(saved.get(2).getReferences());
    }

    /** Catalogue [ADD-11] a: nothing picked (absent or blank) = the creator is the Manager, on both paths. */
    @Test
    void noManagerOrABlankOneMakesTheCreatorTheManager() {
        when(taskManagerResolver.canBeManager(ADMIN_ID, WORKSPACE_ID)).thenReturn(true);

        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("A").build());
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("B").managerId("  ").build());
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(CreateTaskBatchRequest.Row.builder().title("C").managerId("").build(),
                        CreateTaskBatchRequest.Row.builder().title("D").build(),
                        row("E")))
                .build());

        assertEquals(5, saved.size());
        assertEquals(List.of(ADMIN_ID, ADMIN_ID, ADMIN_ID, ADMIN_ID, MANAGER_ID),
                saved.stream().map(Task::getManagerId).toList(), "the creator, unless someone was picked");
        // A blank pick is no pick: never checked as a Manager of its own.
        verify(taskManagerResolver, never()).canBeManager(eq("  "), any());
        verify(taskManagerResolver, never()).canBeManager(eq(""), any());
        // Asked once per single task and once for the whole batch.
        verify(taskManagerResolver, times(3)).canBeManager(ADMIN_ID, WORKSPACE_ID);
    }

    /** The creator is the default only while they could be picked themselves (an active OWNER/ADMIN) — else none. */
    @Test
    void aCreatorWhoCannotBeAManagerLeavesTheTaskWithoutOne() {
        when(taskManagerResolver.canBeManager(ADMIN_ID, WORKSPACE_ID)).thenReturn(false);

        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("A").build());
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(CreateTaskBatchRequest.Row.builder().title("B").build())).build());

        assertEquals(2, saved.size());
        saved.forEach(t -> assertNull(t.getManagerId()));
    }

    /** A batch where every row picked its Manager never asks about the creator. */
    @Test
    void aBatchWhoseRowsAllPickAManagerDoesNotAskAboutTheCreator() {
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(row("One"), row("Two"))).build());

        assertEquals(List.of(MANAGER_ID, MANAGER_ID), saved.stream().map(Task::getManagerId).toList());
        verify(taskManagerResolver, never()).canBeManager(eq(ADMIN_ID), any());
    }

    @Test
    void aSingleTaskWithAManagerWhoCannotManageIsRefusedWith1595() {
        when(taskManagerResolver.canBeManager("editor-1", WORKSPACE_ID)).thenReturn(false);

        AppException ex = assertThrows(AppException.class, () -> taskService.createTask(ADMIN_ID, WORKSPACE_ID,
                CreateTaskRequest.builder().title("A").managerId("editor-1").build()));

        assertEquals(ErrorCode.TASK_MANAGER_INVALID, ex.getErrorCode());
        assertEquals(1595, ex.getErrorCode().getCode());
        verify(taskRepository, never()).save(any());
    }

    /** All-or-nothing, and nothing written first: the bad Manager is on the LAST row. */
    @Test
    void aBatchWithAManagerWhoCannotManageCreatesNothingAndSays1595() {
        when(taskManagerResolver.canBeManager("outsider", WORKSPACE_ID)).thenReturn(false);
        CreateTaskBatchRequest.Row bad = row("Two");
        bad.setManagerId("outsider");

        AppException ex = assertThrows(AppException.class, () -> taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                CreateTaskBatchRequest.builder().rows(List.of(row("One"), bad)).skipInvalid(false).build()));

        assertEquals(ErrorCode.TASK_MANAGER_INVALID, ex.getErrorCode());
        verify(taskRepository, never()).save(any());
    }

    @Test
    void anyOtherBadRowStillRefusesTheBatchWith1134BeforeAnythingIsWritten() {
        CreateTaskBatchRequest.Row bad = row("Two");
        bad.setJobPriceUSD(new BigDecimal("-1"));

        AppException ex = assertThrows(AppException.class, () -> taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                CreateTaskBatchRequest.builder().rows(List.of(row("One"), bad)).skipInvalid(false).build()));

        assertEquals(ErrorCode.TASK_BATCH_ROW_INVALID, ex.getErrorCode());
        verify(taskRepository, never()).save(any());
    }

    @Test
    void withSkipInvalidARowWithABadManagerIsSkippedWithTheReason() {
        when(taskManagerResolver.canBeManager("outsider", WORKSPACE_ID)).thenReturn(false);
        CreateTaskBatchRequest.Row bad = row("Two");
        bad.setManagerId("outsider");

        TaskBatchResultResponse result = taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                CreateTaskBatchRequest.builder().rows(List.of(row("One"), bad)).skipInvalid(true).build());

        assertEquals(1, result.getCount());
        assertEquals(1, result.getSkipped().size());
        assertEquals(1, result.getSkipped().get(0).getRowIndex());
        assertEquals(ErrorCode.TASK_MANAGER_INVALID.getMessage(), result.getSkipped().get(0).getReason());
        verify(taskRepository, times(1)).save(any());
    }

    /**
     * [ADD-02] b: the Delivery folder is empty at creation on every path — a {@code fileLink} sent with a create (an older
     * client, an API caller) is never stored; it is set later, on the task, where the editor delivers.
     */
    @Test
    void aFileLinkSentWithACreateIsNeverStored() {
        CreateTaskRequest one = single("One");
        one.setFileLink("https://delivery.example.com/d1");

        taskService.createTask(ADMIN_ID, WORKSPACE_ID, one);
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder().rows(List.of(row("Two"))).build());

        assertNull(saved.get(0).getFileLink());
        assertNull(saved.get(1).getFileLink());
        assertEquals("https://submit.example.com/s1",
                TaskResourceFormat.parseResources(saved.get(0).getResources()).submissionFolder(),
                "the Submission still lands in its own field");
    }

    // ---- QA R3 VQ-05: one wage figure on every create path --------------------------------------------------------------

    @Test
    void vq05_valueOnly_setsWageVndAndTheAgreedPay_onTheSingleAndTheBatchPath() {
        CreateTaskRequest one = single("One");
        one.setWageVND(null);
        one.setValue(new BigDecimal("700000"));
        CreateTaskBatchRequest.Row two = row("Two");
        two.setWageVND(null);
        two.setValue(new BigDecimal("700000"));

        taskService.createTask(ADMIN_ID, WORKSPACE_ID, one);
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder().rows(List.of(two)).build());

        for (Task t : saved) {
            assertEquals(0, new BigDecimal("700000").compareTo(t.getValue()), "value");
            assertEquals(0, new BigDecimal("700000").compareTo(t.getWageVND()), "wageVND follows value");
            assertEquals(0, new BigDecimal("700000").compareTo(t.getEditorAmount()), "agreed pay (VND) follows it");
            // 120 USD × 25 000 − 700 000
            assertEquals(0, new BigDecimal("2300000").compareTo(t.getProfitVND()), "profit from the one wage");
        }
    }

    @Test
    void vq05_wageVndOnly_setsValue() {
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, single("One"));

        assertEquals(0, new BigDecimal("900000").compareTo(saved.get(0).getValue()));
        assertEquals(0, new BigDecimal("900000").compareTo(saved.get(0).getWageVND()));
    }

    @Test
    void vq05_valueAndWageVndDisagree_singleRefused1601_batchRefused1601OrSkipped_nothingWrittenWhenRefused() {
        CreateTaskRequest one = single("One");
        one.setValue(new BigDecimal("1"));
        AppException single = assertThrows(AppException.class, () -> taskService.createTask(ADMIN_ID, WORKSPACE_ID, one));
        assertEquals(ErrorCode.TASK_WAGE_MISMATCH, single.getErrorCode());

        CreateTaskBatchRequest.Row bad = row("Bad");
        bad.setValue(new BigDecimal("1"));
        AppException batch = assertThrows(AppException.class, () -> taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                CreateTaskBatchRequest.builder().rows(List.of(row("Good"), bad)).skipInvalid(false).build()));
        assertEquals(ErrorCode.TASK_WAGE_MISMATCH, batch.getErrorCode());
        verify(taskRepository, never()).save(any());

        TaskBatchResultResponse skipped = taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                CreateTaskBatchRequest.builder().rows(List.of(row("Good"), bad)).skipInvalid(true).build());
        assertEquals(1, skipped.getCount());
        assertEquals(ErrorCode.TASK_WAGE_MISMATCH.getMessage(), skipped.getSkipped().get(0).getReason());

        // The same amount in another scale is one figure.
        CreateTaskRequest same = single("Same");
        same.setValue(new BigDecimal("900000.00"));
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, same);
        assertEquals(0, new BigDecimal("900000").compareTo(saved.get(saved.size() - 1).getValue()));
    }

    /** A task created without an editor has no assigner — the picked Manager is still kept. */
    @Test
    void theManagerIsKeptWithoutAnEditor() {
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("Queue").managerId(MANAGER_ID)
                .build());

        Task t = saved.get(0);
        assertEquals(MANAGER_ID, t.getManagerId());
        assertNull(t.getAssignedById());
        assertNotEquals(t.getManagerId(), t.getAssignedById());
        assertTrue(TaskStatusCatalog.WAITING_FOR_ASSIGN.equals(t.getStatus()));
    }
}
