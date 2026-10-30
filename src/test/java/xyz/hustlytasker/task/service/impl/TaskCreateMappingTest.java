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
    /** V108: what the wizard sends (an ISO moment with its offset) and what is stored (UTC). */
    private static final String DEADLINE_SENT = "2026-11-03T18:30:00+07:00";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 11, 3, 11, 30);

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
                .title(title).clientId(42).assigneeId(EDITOR_ID).managerId(MANAGER_ID).deadline(DEADLINE_SENT)
                .type("Long form").kind(TaskKind.MEDIA).jobPriceUSD(new BigDecimal("120")).wageVND(new BigDecimal("900000"))
                .exchangeRate(new BigDecimal("25000")).notesEn("<p>Cut to 30s</p>")
                .collectFilesLink("https://collect.example.com/k1").links(links())
                .build();
    }

    private static CreateTaskBatchRequest.Row row(String title) {
        return CreateTaskBatchRequest.Row.builder()
                .title(title).clientId(42).assigneeId(EDITOR_ID).managerId(MANAGER_ID).deadline(DEADLINE_SENT)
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
        read.put("deadlineAllDay", Task::getDeadlineAllDay);
        read.put("deadlineTimeZone", Task::getDeadlineTimeZone);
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

    // ---- Bulk-create currency: the price and the editor's pay in their own currencies, converted like the Pricing cell -----

    private void givenRates() {
        when(fxRateService.current()).thenReturn(new xyz.hustlytasker.common.fx.FxRates(Map.of(
                xyz.hustlytasker.common.fx.BillingCurrency.USD, new BigDecimal("26000"),
                xyz.hustlytasker.common.fx.BillingCurrency.AUD, new BigDecimal("17000"),
                xyz.hustlytasker.common.fx.BillingCurrency.EUR, new BigDecimal("28000")),
                Instant.parse("2026-10-26T00:00:00Z"), true));
    }

    /** Every wizard field, priced in currencies — none of jobPriceUSD/wageVND/value/exchangeRate. */
    private static CreateTaskRequest currencySingle(String title) {
        return CreateTaskRequest.builder()
                .title(title).clientId(42).assigneeId(EDITOR_ID).managerId(MANAGER_ID).deadline(DEADLINE_SENT)
                .type("Long form").kind(TaskKind.MEDIA).notesEn("<p>Cut to 30s</p>")
                .collectFilesLink("https://collect.example.com/k1").links(links())
                .clientCurrency("AUD").clientPrice(new BigDecimal("100"))
                .editorCurrency("USD").editorAmount(new BigDecimal("40"))
                .build();
    }

    private static CreateTaskBatchRequest.Row currencyRow(String title) {
        return CreateTaskBatchRequest.Row.builder()
                .title(title).clientId(42).assigneeId(EDITOR_ID).managerId(MANAGER_ID).deadline(DEADLINE_SENT)
                .type("Long form").kind(TaskKind.MEDIA).notesEn("<p>Cut to 30s</p>")
                .collectFilesLink("https://collect.example.com/k1").links(links())
                .clientCurrency("AUD").clientPrice(new BigDecimal("100"))
                .editorCurrency("USD").editorAmount(new BigDecimal("40"))
                .build();
    }

    private static void assertMoney(String expected, BigDecimal actual, String what) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), what + ": expected " + expected + " but was " + actual);
    }

    @Test
    void currency_theSingleTaskAndEveryBatchRowAreConvertedAsThePricingCellConvertsThem() {
        givenRates();

        taskService.createTask(ADMIN_ID, WORKSPACE_ID, currencySingle("One"));
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(currencyRow("Two"), currencyRow("Three"))).skipInvalid(false).build());

        assertEquals(3, saved.size());
        for (Task t : saved) {
            assertEquals("AUD", t.getClientCurrency());
            assertMoney("100", t.getClientPrice(), "clientPrice");
            // 100 AUD × 17000 / 26000 = 65.38 USD, at today's rate
            assertMoney("65.38", t.getJobPriceUSD(), "jobPriceUSD");
            assertMoney("26000", t.getExchangeRate(), "exchangeRate");
            assertEquals("USD", t.getEditorCurrency());
            assertMoney("40", t.getEditorAmount(), "editorAmount");
            // 40 USD × 26000 = 1 040 000 đ — what payroll counts (value) and profit reads (wageVND)
            assertMoney("1040000", t.getValue(), "value");
            assertMoney("1040000", t.getWageVND(), "wageVND");
            // 65.38 × 26000 − 1 040 000
            assertMoney("659880.00", t.getProfitVND(), "profitVND");
        }
        Map<String, Object> one = columns(saved.get(0));
        assertEquals(one, columns(saved.get(1)), "batch row 1 = the single task, column by column");
        assertEquals(one, columns(saved.get(2)), "batch row 2 = the single task, column by column");
        assertEquals(MANAGER_ID, saved.get(0).getManagerId(), "the other fields still land in their columns");
        assertEquals("<p>Cut to 30s</p>", saved.get(0).getNotesEn());
    }

    @Test
    void currency_aPartialSetTakesWhatAFreshTaskHolds() {
        givenRates();

        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("Price only")
                .clientCurrency("eur").clientPrice(new BigDecimal("10")).build());
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(CreateTaskBatchRequest.Row.builder().title("Pay only")
                        .editorCurrency("AUD").editorAmount(new BigDecimal("50")).build())).build());

        Task priceOnly = saved.get(0);
        assertEquals("EUR", priceOnly.getClientCurrency(), "a code in any case is stored by its name");
        // 10 EUR × 28000 / 26000 = 10.77 USD
        assertMoney("10.77", priceOnly.getJobPriceUSD(), "jobPriceUSD");
        assertEquals("VND", priceOnly.getEditorCurrency(), "no pay sent = dong");
        assertMoney("0", priceOnly.getEditorAmount(), "editorAmount");
        assertMoney("0", priceOnly.getValue(), "value");
        assertMoney("0", priceOnly.getWageVND(), "wageVND");

        Task payOnly = saved.get(1);
        assertEquals("USD", payOnly.getClientCurrency(), "no price sent = dollars");
        assertMoney("0", payOnly.getClientPrice(), "clientPrice");
        assertMoney("0", payOnly.getJobPriceUSD(), "jobPriceUSD");
        assertMoney("26000", payOnly.getExchangeRate(), "exchangeRate");
        // 50 AUD × 17000
        assertMoney("850000", payOnly.getValue(), "value");
        assertMoney("850000", payOnly.getWageVND(), "wageVND");
        assertMoney("-850000", payOnly.getProfitVND(), "profitVND");
    }

    /** Old clients (a cached web bundle, the API, MCP) send only jobPriceUSD/wageVND: today's mapping, no rate table read. */
    @Test
    void currency_aRequestWithoutCurrenciesKeepsTheDollarDongPathAndReadsNoRateTable() {
        givenRates();

        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("Old")
                .jobPriceUSD(new BigDecimal("120")).wageVND(new BigDecimal("900000")).build());
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(row("Old row"))).build());

        for (Task t : saved) {
            assertEquals("USD", t.getClientCurrency());
            assertMoney("120", t.getClientPrice(), "clientPrice");
            assertMoney("120", t.getJobPriceUSD(), "jobPriceUSD");
            assertEquals("VND", t.getEditorCurrency());
            assertMoney("900000", t.getEditorAmount(), "editorAmount");
            assertMoney("900000", t.getValue(), "value");
            assertMoney("900000", t.getWageVND(), "wageVND");
        }
        verify(fxRateService, never()).current();
    }

    @Test
    void currency_aBatchReadsTheRateTableOnceForAllItsRows() {
        givenRates();

        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(currencyRow("One"), currencyRow("Two"), currencyRow("Three"))).build());

        assertEquals(3, saved.size());
        verify(fxRateService, times(1)).current();
    }

    @Test
    void currency_aRateServiceWithNothingFallsBackToTheBuiltInTable() {
        when(fxRateService.current()).thenReturn(null);

        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder().title("Fallback")
                .clientCurrency("USD").clientPrice(new BigDecimal("10")).build());

        assertMoney(xyz.hustlytasker.common.fx.BillingCurrency.USD.fallbackVnd().toPlainString(),
                saved.get(0).getExchangeRate(), "exchangeRate");
    }

    /** A currency field with any of the four old money fields: two prices — refused, nothing written. */
    @Test
    void currency_mixedWithAnyOldMoneyFieldIsRefusedOnBothPaths() {
        givenRates();
        List<java.util.function.Consumer<CreateTaskRequest>> oldSingle = List.of(
                r -> r.setJobPriceUSD(new BigDecimal("120")),
                r -> r.setWageVND(new BigDecimal("900000")),
                r -> r.setValue(new BigDecimal("900000")),
                r -> r.setExchangeRate(new BigDecimal("25000")));
        List<java.util.function.Consumer<CreateTaskBatchRequest.Row>> oldRow = List.of(
                r -> r.setJobPriceUSD(new BigDecimal("120")),
                r -> r.setWageVND(new BigDecimal("900000")),
                r -> r.setValue(new BigDecimal("900000")),
                r -> r.setExchangeRate(new BigDecimal("25000")));

        for (int i = 0; i < 4; i++) {
            CreateTaskRequest single = CreateTaskRequest.builder().title("Mixed " + i)
                    .editorCurrency("USD").build();
            oldSingle.get(i).accept(single);
            AppException ex = assertThrows(AppException.class, () -> taskService.createTask(ADMIN_ID, WORKSPACE_ID, single));
            assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
            assertEquals(400, ex.getErrorCode().getHttpStatus().value());
            assertTrue(ex.getMessage().endsWith(TaskCreateMapper.MIXED_PRICING), ex.getMessage());

            CreateTaskBatchRequest.Row bad = currencyRow("Bad " + i);
            oldRow.get(i).accept(bad);
            AppException batch = assertThrows(AppException.class, () -> taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                    CreateTaskBatchRequest.builder().rows(List.of(currencyRow("Good"), bad)).skipInvalid(false).build()));
            assertEquals(ErrorCode.TASK_BATCH_ROW_INVALID, batch.getErrorCode());
            assertTrue(saved.size() == i, "nothing written by a refused batch");

            TaskBatchResultResponse skipped = taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                    CreateTaskBatchRequest.builder().rows(List.of(currencyRow("Good"), bad)).skipInvalid(true).build());
            assertEquals(1, skipped.getCount());
            assertEquals(1, skipped.getSkipped().get(0).getRowIndex());
            assertEquals(TaskCreateMapper.MIXED_PRICING, skipped.getSkipped().get(0).getReason());
        }
        assertEquals(4, saved.size(), "only the good row of each skipInvalid batch");
        saved.forEach(t -> assertEquals("Good", t.getTitle()));
    }

    @Test
    void currency_aCurrencyNobodyBillsInIs1511OnBothPaths() {
        givenRates();

        for (CreateTaskRequest bad : List.of(
                CreateTaskRequest.builder().title("A").clientCurrency("JPY").clientPrice(BigDecimal.ONE).build(),
                CreateTaskRequest.builder().title("B").editorCurrency("BTC").build(),
                CreateTaskRequest.builder().title("C").clientCurrency("").build())) {
            AppException ex = assertThrows(AppException.class, () -> taskService.createTask(ADMIN_ID, WORKSPACE_ID, bad));
            assertEquals(ErrorCode.TASK_CURRENCY_UNSUPPORTED, ex.getErrorCode());
        }
        verify(taskRepository, never()).save(any());

        CreateTaskBatchRequest.Row bad = currencyRow("Bad");
        bad.setEditorCurrency("JPY");
        AppException batch = assertThrows(AppException.class, () -> taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                CreateTaskBatchRequest.builder().rows(List.of(currencyRow("Good"), bad)).skipInvalid(false).build()));
        assertEquals(ErrorCode.TASK_CURRENCY_UNSUPPORTED, batch.getErrorCode());
        assertEquals(1511, batch.getErrorCode().getCode());
        verify(taskRepository, never()).save(any());

        TaskBatchResultResponse skipped = taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                CreateTaskBatchRequest.builder().rows(List.of(currencyRow("Good"), bad)).skipInvalid(true).build());
        assertEquals(1, skipped.getCount());
        assertEquals(ErrorCode.TASK_CURRENCY_UNSUPPORTED.getMessage(), skipped.getSkipped().get(0).getReason());
    }

    @Test
    void currency_aNegativeOrTooPreciseAmountInABatchRowIsRefusedOrSkipped() {
        givenRates();
        Map<String, java.util.function.Consumer<CreateTaskBatchRequest.Row>> cases = new LinkedHashMap<>();
        cases.put("clientPrice không được âm", r -> r.setClientPrice(new BigDecimal("-0.01")));
        cases.put("editorAmount không được âm", r -> r.setEditorAmount(new BigDecimal("-1")));
        cases.put("clientPrice tối đa 15 chữ số phần nguyên và 2 chữ số thập phân",
                r -> r.setClientPrice(new BigDecimal("1.005")));
        cases.put("editorAmount tối đa 15 chữ số phần nguyên và 2 chữ số thập phân",
                r -> r.setEditorAmount(new BigDecimal("1234567890123456")));

        cases.forEach((reason, breakIt) -> {
            CreateTaskBatchRequest.Row bad = currencyRow("Bad");
            breakIt.accept(bad);
            AppException ex = assertThrows(AppException.class, () -> taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                    CreateTaskBatchRequest.builder().rows(List.of(currencyRow("Good"), bad)).skipInvalid(false).build()));
            assertEquals(ErrorCode.TASK_BATCH_ROW_INVALID, ex.getErrorCode(), reason);

            TaskBatchResultResponse skipped = taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                    CreateTaskBatchRequest.builder().rows(List.of(currencyRow("Good"), bad)).skipInvalid(true).build());
            assertEquals(reason, skipped.getSkipped().get(0).getReason());
        });
        assertEquals(4, saved.size(), "only the good rows of the skipInvalid batches");

        // At the limits: 15 integer digits, 2 decimals, and trailing zeros that are no extra precision.
        CreateTaskBatchRequest.Row limits = currencyRow("Limits");
        limits.setClientPrice(new BigDecimal("999999999999999.99"));
        limits.setEditorAmount(new BigDecimal("1.500"));
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder().rows(List.of(limits)).build());
        assertEquals(5, saved.size());
        assertMoney("1.50", saved.get(4).getEditorAmount(), "editorAmount");
    }

    /** A Java caller (not through bean validation) gets the same amount rule on the single path. */
    @Test
    void currency_aNegativeAmountOnTheSinglePathIs400() {
        givenRates();

        AppException ex = assertThrows(AppException.class, () -> taskService.createTask(ADMIN_ID, WORKSPACE_ID,
                CreateTaskRequest.builder().title("A").clientCurrency("USD").clientPrice(new BigDecimal("-1")).build()));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        verify(taskRepository, never()).save(any());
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

    // ---- V108: deadline time zones ----------------------------------------------------------------------------------

    private Task createWith(java.util.function.UnaryOperator<CreateTaskRequest.CreateTaskRequestBuilder> deadline) {
        saved.clear();
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, deadline.apply(CreateTaskRequest.builder().title("TZ")
                .clientId(42).managerId(MANAGER_ID)).build());
        return saved.get(0);
    }

    @Test
    void createWithZ_storesThatMomentInTheCallersZone() {
        when(userRepository.findById(ADMIN_ID)).thenReturn(Optional.of(xyz.hustlytasker.user.entity.User.builder()
                .id(ADMIN_ID).timeZone("Europe/London").build()));
        Task t = createWith(b -> b.deadline("2026-10-29T11:00:00Z"));
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), t.getDeadline());
        assertEquals(Boolean.FALSE, t.getDeadlineAllDay());
        assertEquals("Europe/London", t.getDeadlineTimeZone(), "no zone sent: the caller's own");
    }

    @Test
    void createWithAnOffset_andANamedZone() {
        Task t = createWith(b -> b.deadline("2026-10-29T18:00:00+07:00").deadlineTimeZone("Asia/Ho_Chi_Minh"));
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), t.getDeadline());
        assertEquals("Asia/Ho_Chi_Minh", t.getDeadlineTimeZone());
    }

    @Test
    void createWithADateAllDayAndZone() {
        Task t = createWith(b -> b.deadlineDate("2026-10-29").deadlineAllDay(true).deadlineTimeZone("Europe/London"));
        assertEquals(LocalDateTime.of(2026, 10, 29, 23, 59, 59), t.getDeadline());
        assertEquals(Boolean.TRUE, t.getDeadlineAllDay());
        assertEquals("Europe/London", t.getDeadlineTimeZone());
    }

    @Test
    void createWithALegacyZoneLessValue_isVietnamWallTime() {
        when(userRepository.findById(ADMIN_ID)).thenReturn(Optional.of(xyz.hustlytasker.user.entity.User.builder()
                .id(ADMIN_ID).timeZone("Europe/London").build()));
        Task timed = createWith(b -> b.deadline("2026-10-29T18:00:00"));
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), timed.getDeadline());
        assertEquals("Asia/Ho_Chi_Minh", timed.getDeadlineTimeZone(), "legacy = Vietnam, whatever the caller's zone");
        Task wholeDay = createWith(b -> b.deadline("2026-10-29T00:00:00"));
        assertEquals(Boolean.TRUE, wholeDay.getDeadlineAllDay());
        assertEquals(LocalDateTime.of(2026, 10, 29, 16, 59, 59), wholeDay.getDeadline());
    }

    @Test
    void createWithABadZoneOrValueIs400_andNothingIsWritten() {
        for (java.util.function.UnaryOperator<CreateTaskRequest.CreateTaskRequestBuilder> bad : List.<java.util.function.UnaryOperator<CreateTaskRequest.CreateTaskRequestBuilder>>of(
                b -> b.deadline("2026-10-29T11:00:00Z").deadlineTimeZone("Mars/Olympus"),
                b -> b.deadline("next friday"),
                b -> b.deadlineDate("2026-10-29").deadlineAllDay(false))) {
            saved.clear();
            AppException e = assertThrows(AppException.class, () -> taskService.createTask(ADMIN_ID, WORKSPACE_ID,
                    bad.apply(CreateTaskRequest.builder().title("TZ").clientId(42).managerId(MANAGER_ID)).build()));
            assertEquals(ErrorCode.BAD_REQUEST, e.getErrorCode());
            assertTrue(saved.isEmpty());
        }
    }

    @Test
    void aBatchRowWithABadZoneIsSkipped_orRefusesTheBatch() {
        CreateTaskBatchRequest.Row bad = row("Bad");
        bad.setDeadlineTimeZone("Not/AZone");
        saved.clear();
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(row("Good"), bad)).skipInvalid(true).build());
        assertEquals(1, saved.size());
        assertEquals(DEADLINE, saved.get(0).getDeadline());
        saved.clear();
        AppException e = assertThrows(AppException.class, () -> taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID,
                CreateTaskBatchRequest.builder().rows(List.of(row("Good"), bad)).skipInvalid(false).build()));
        assertEquals(ErrorCode.TASK_BATCH_ROW_INVALID, e.getErrorCode());
        assertTrue(saved.isEmpty());
    }
}
