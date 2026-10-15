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
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.task.dto.request.UpdateTaskPricingRequest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task Pricing ({@code PATCH /tasks/{taskId}/pricing}): the client's price is quoted in their currency and converted to
 * US dollars at the rate the server holds; the editor's pay lands in value and wageVND alike (payroll counts value);
 * an unchanged quote keeps the rate it was converted at.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskPricingTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String TASK_ID = "task-1";
    private static final LocalDateTime EXISTING_DEADLINE = LocalDateTime.of(2026, 9, 1, 0, 0);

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
    @Mock private TaskTransitionGuard taskTransitionGuard;

    // F17 F: TaskServiceImpl giờ gọi EntitlementsService trên MỌI đường ghi — thiếu mock này thì @InjectMocks để field null và NPE.
    @Mock private xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    // Spec v2 §14: mọi đường đổi status của TaskServiceImpl ghi lịch sử qua recorder — thiếu mock này thì @InjectMocks để field null và NPE.
    @Mock private xyz.hustlytasker.task.util.TaskStatusRecorder taskStatusRecorder;
    // W2/W4: every single-task write response passes through the C3-aware overdue flags — identity here.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskDeadlineFlags taskDeadlineFlags;

    @org.mockito.Mock private xyz.hustlytasker.task.resource.TaskResourceService taskResources;
    @InjectMocks
    private TaskServiceImpl taskService;

    @org.junit.jupiter.api.BeforeEach
    void deadlineFlagsPassThrough() {
        org.mockito.Mockito.lenient().when(taskDeadlineFlags.apply(org.mockito.ArgumentMatchers.any(
                xyz.hustlytasker.task.dto.response.TaskResponse.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @BeforeEach
    void setUp() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().name("Tháng 8/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));
    }

    private void givenTask(String currency, String clientPrice, String jobPriceUSD, String rate) {
        Task task = Task.builder()
                .id(TASK_ID).title("Dựng video A").workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.IN_PROGRESS)
                .value(new BigDecimal("300000"))
                .wageVND(new BigDecimal("300000"))
                .clientCurrency(currency)
                .clientPrice(clientPrice == null ? null : new BigDecimal(clientPrice))
                .jobPriceUSD(new BigDecimal(jobPriceUSD))
                .exchangeRate(new BigDecimal(rate))
                .isArchived(false)
                .version(4)
                .build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(taskRepository.casUpdatePricing(anyString(), anyString(), any(), anyString(), any(), any(), any(), any(), any(), any(Integer.class)))
                .thenReturn(1);
        when(fxRateService.current()).thenReturn(new FxRates(Map.of(
                BillingCurrency.USD, new BigDecimal("26000"),
                BillingCurrency.AUD, new BigDecimal("17000")), Instant.parse("2026-10-03T00:00:00Z"), true));
    }

    @Test
    void aPriceInAustralianDollarsIsConvertedToUsAtTheCurrentRate() {
        givenTask("USD", "50", "50", "25300");

        taskService.updatePricing(ADMIN_ID, TASK_ID, UpdateTaskPricingRequest.builder()
                .clientCurrency("aud").clientPrice(new BigDecimal("100")).editorAmount(new BigDecimal("400000")).version(4)
                .build());

        // 100 AUD × 17000 / 26000 = 65.38 USD; profit = 65.38 × 26000 − 400000.
        verify(taskRepository).casUpdatePricing(TASK_ID, "AUD", new BigDecimal("100.00"), "VND", new BigDecimal("400000.00"),
                new BigDecimal("65.38"), new BigDecimal("26000"), new BigDecimal("400000"), new BigDecimal("1299880.00"), 4);
    }

    @Test
    void changingOnlyTheEditorsPayKeepsTheRateTheQuoteWasConvertedAt() {
        givenTask("AUD", "100", "65.38", "26000");
        when(fxRateService.current()).thenReturn(new FxRates(Map.of(
                BillingCurrency.USD, new BigDecimal("27000"),
                BillingCurrency.AUD, new BigDecimal("18000")), Instant.parse("2026-10-04T00:00:00Z"), true));

        taskService.updatePricing(ADMIN_ID, TASK_ID, UpdateTaskPricingRequest.builder()
                .clientCurrency("AUD").clientPrice(new BigDecimal("100")).editorAmount(new BigDecimal("500000")).version(4)
                .build());

        verify(taskRepository).casUpdatePricing(TASK_ID, "AUD", new BigDecimal("100.00"), "VND", new BigDecimal("500000.00"),
                new BigDecimal("65.38"), new BigDecimal("26000"), new BigDecimal("500000"), new BigDecimal("1199880.00"), 4);
    }

    @Test
    void aDollarPriceIsStoredAsIsWithTodaysRate() {
        givenTask("USD", "50", "50", "25300");

        taskService.updatePricing(ADMIN_ID, TASK_ID, UpdateTaskPricingRequest.builder()
                .clientCurrency("USD").clientPrice(new BigDecimal("80")).editorAmount(new BigDecimal("0")).version(4)
                .build());

        verify(taskRepository).casUpdatePricing(TASK_ID, "USD", new BigDecimal("80.00"), "VND", new BigDecimal("0.00"),
                new BigDecimal("80.00"), new BigDecimal("26000"), new BigDecimal("0"), new BigDecimal("2080000.00"), 4);
    }

    @Test
    void aCurrencyNobodyBillsInIsRefused() {
        givenTask("USD", "50", "50", "25300");

        AppException ex = assertThrows(AppException.class, () -> taskService.updatePricing(ADMIN_ID, TASK_ID,
                UpdateTaskPricingRequest.builder()
                        .clientCurrency("JPY").clientPrice(new BigDecimal("100")).editorAmount(BigDecimal.ZERO).version(4)
                        .build()));
        assertEquals(ErrorCode.TASK_CURRENCY_UNSUPPORTED, ex.getErrorCode());
        verify(taskRepository, never()).casUpdatePricing(anyString(), anyString(), any(), anyString(), any(), any(), any(),
                any(), any(), any(Integer.class));
    }

    @Test
    void aDongPriceAndAnEditorPaidInDollarsAreBothConvertedToTheRightUnits() {
        givenTask("USD", "50", "50", "25300");

        taskService.updatePricing(ADMIN_ID, TASK_ID, UpdateTaskPricingRequest.builder()
                .clientCurrency("VND").clientPrice(new BigDecimal("2600000"))
                .editorCurrency("USD").editorAmount(new BigDecimal("40")).version(4)
                .build());

        // 2,600,000 đ / 26000 = 100.00 USD; the editor's 40 USD = 1,040,000 đ, which payroll counts.
        verify(taskRepository).casUpdatePricing(TASK_ID, "VND", new BigDecimal("2600000.00"), "USD",
                new BigDecimal("40.00"), new BigDecimal("100.00"), new BigDecimal("26000"), new BigDecimal("1040000"),
                new BigDecimal("1560000.00"), 4);
    }

    @Test void clientCurrencyAlonePreservesBothAmountsAndEditorCurrency() {
        givenTask("USD", "12.50", "12.50", "25300");
        taskService.updatePricing(ADMIN_ID, TASK_ID, UpdateTaskPricingRequest.builder().clientCurrency("AUD").version(4).build());
        verify(taskRepository).casUpdatePricing(org.mockito.ArgumentMatchers.eq(TASK_ID), org.mockito.ArgumentMatchers.eq("AUD"),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("12.50")), org.mockito.ArgumentMatchers.eq("VND"),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("300000.00")), any(),any(),any(),any(),org.mockito.ArgumentMatchers.eq(4));
    }
    @Test void editorCurrencyAlonePreservesItsNumericAmountAndClientQuote() {
        givenTask("AUD", "20.50", "13.40", "25300");
        taskService.updatePricing(ADMIN_ID, TASK_ID, UpdateTaskPricingRequest.builder().editorCurrency("USD").version(4).build());
        verify(taskRepository).casUpdatePricing(org.mockito.ArgumentMatchers.eq(TASK_ID), org.mockito.ArgumentMatchers.eq("AUD"),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("20.50")), org.mockito.ArgumentMatchers.eq("USD"),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("300000.00")), org.mockito.ArgumentMatchers.eq(new BigDecimal("13.40")),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("25300")), any(),any(),org.mockito.ArgumentMatchers.eq(4));
    }
    @Test void zeroClientAmountIsAChangeAndDoesNotClearEditorPay() {
        givenTask("USD", "50", "50", "25300");
        taskService.updatePricing(ADMIN_ID, TASK_ID, UpdateTaskPricingRequest.builder().clientPrice(BigDecimal.ZERO).version(4).build());
        verify(taskRepository).casUpdatePricing(org.mockito.ArgumentMatchers.eq(TASK_ID), org.mockito.ArgumentMatchers.eq("USD"),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("0.00")), org.mockito.ArgumentMatchers.eq("VND"),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("300000.00")), any(),any(),any(),any(),org.mockito.ArgumentMatchers.eq(4));
    }
    @Test void omittedCurrencyPreservesNonDefaultEditorCurrency() {
        givenTask("USD", "50", "50", "25300");
        var stored = taskRepository.findById(TASK_ID).orElseThrow();
        stored.setEditorCurrency("AUD"); stored.setEditorAmount(new BigDecimal("20"));
        taskService.updatePricing(ADMIN_ID, TASK_ID, UpdateTaskPricingRequest.builder().editorAmount(new BigDecimal("25")).version(4).build());
        verify(taskRepository).casUpdatePricing(org.mockito.ArgumentMatchers.eq(TASK_ID), org.mockito.ArgumentMatchers.eq("USD"),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("50.00")), org.mockito.ArgumentMatchers.eq("AUD"),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("25.00")), any(),any(),any(),any(),org.mockito.ArgumentMatchers.eq(4));
    }
}
