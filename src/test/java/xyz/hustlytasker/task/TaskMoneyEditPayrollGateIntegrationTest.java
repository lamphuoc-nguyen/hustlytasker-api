package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AF Giai đoạn F (AF-16, Q-AF-8 = (a)) — sửa tiền task khi kỳ lương của task đã đóng bị chặn ở CẢ đường lẻ {@code PATCH /tasks/{id}}
 * lẫn đường lô {@code bulk/update}. Chỉ chặn khi một trường tiền THẬT SỰ đổi.
 *
 * <p>Payroll period round A (KE-HOACH-KY-LUONG §4.3): kỳ = {@code Task.payrollPeriodId}; đóng = kỳ LOCKED hoặc CLOSED (⇒ 1197, cả
 * kỳ) hoặc assignee của task đã có {@code Payroll} PAID trong kỳ đó (⇒ 1348, chỉ task của người đó). Task không có kỳ, kỳ OPEN, dòng
 * REVERTED ⇒ không chặn. {@code PayrollLock} và {@code Workspace.cycleMonth/cycleYear} không còn được đọc.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskMoneyEditPayrollGateIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired PayrollLockRepository payrollLockRepository;
    @Autowired PayrollRepository payrollRepository;

    @Test
    void aLockedPeriodRefusesAMoneyEditOnTheSingleAndTheBulkPath() throws Exception {
        Fixture f = fixture("gate_locked", PayrollPeriodStatus.LOCKED);
        Task assigned = newTask(f, f.editor().getId(), f.period().getId());
        Task unassigned = newTask(f, null, f.period().getId());

        editOne(f.admin(), assigned, Map.of("value", 200, "version", 0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PAYROLL_CYCLE_LOCKED.getCode()));
        editOne(f.admin(), unassigned, Map.of("jobPriceUSD", 5, "version", 0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PAYROLL_CYCLE_LOCKED.getCode()));
        Task untouched = reload(assigned);
        assertEquals(0, untouched.getVersion());
        assertEquals(0, new BigDecimal("100").compareTo(untouched.getValue()));

        editBulk(f, Map.of("items", List.of(item(assigned, 0), item(unassigned, 0)), "exchangeRate", 30000))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(0))
                .andExpect(jsonPath("$.data.results[0].code").value(ErrorCode.PAYROLL_CYCLE_LOCKED.getCode()))
                .andExpect(jsonPath("$.data.results[1].code").value(ErrorCode.PAYROLL_CYCLE_LOCKED.getCode()));

        // Không đụng tiền ⇒ qua. Gửi lại đúng số tiền đang có (FE gửi cả form) ⇒ cũng qua.
        editOne(f.admin(), assigned, Map.of("notesVi", "chỉ ghi chú", "version", 0)).andExpect(status().isOk());
        editOne(f.admin(), assigned, Map.of("value", new BigDecimal("100.00"), "version", 1)).andExpect(status().isOk());
        editBulk(f, Map.of("items", List.of(item(assigned, 2), item(unassigned, 0)), "notesVi", "lô ghi chú"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(2));
    }

    @Test
    void aClosedPeriodFreezesTheMoneyToo() throws Exception {
        Fixture f = fixture("gate_closed", PayrollPeriodStatus.CLOSED);
        Task assigned = newTask(f, f.editor().getId(), f.period().getId());

        editOne(f.admin(), assigned, Map.of("value", 200, "version", 0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PAYROLL_CYCLE_LOCKED.getCode()));
        assertEquals(0, new BigDecimal("100").compareTo(reload(assigned).getValue()));
    }

    @Test
    void aPaidAssigneeFreezesTheMoneyOfTheirOwnTasksOfThatPeriodOnly() throws Exception {
        Fixture f = fixture("gate_paid", PayrollPeriodStatus.OPEN);
        payrollRepository.save(paid(f, f.editor(), f.period(), Payroll.STATUS_PAID));
        Task paidEditors = newTask(f, f.editor().getId(), f.period().getId());
        Task othersTask = newTask(f, f.other().getId(), f.period().getId());
        Task unassigned = newTask(f, null, f.period().getId());
        // The same editor's task in ANOTHER (open) period of the workspace is not frozen by a payment of this one.
        PayrollPeriod next = period(f.ws(), "gate_paid_next", PayrollPeriodStatus.OPEN);
        Task nextPeriodTask = newTask(f, f.editor().getId(), next.getId());

        editOne(f.admin(), paidEditors, Map.of("wageVND", 1, "version", 0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_ASSIGNEE_ALREADY_PAID.getCode()));
        editOne(f.admin(), othersTask, Map.of("wageVND", 1, "version", 0)).andExpect(status().isOk());
        editOne(f.admin(), nextPeriodTask, Map.of("wageVND", 1, "version", 0)).andExpect(status().isOk());

        editBulk(f, Map.of("items", List.of(item(paidEditors, 0), item(unassigned, 0)), "value", 5))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.results[0].code").value(ErrorCode.TASK_ASSIGNEE_ALREADY_PAID.getCode()))
                .andExpect(jsonPath("$.data.results[1].ok").value(true));
        assertEquals(0, new BigDecimal("5").compareTo(reload(unassigned).getValue()));
    }

    @Test
    void noPeriodAnOpenPeriodOrARevertedPaymentFreezeNothing() throws Exception {
        // A task without a period: nothing to close — even with a locked legacy PayrollLock row on the workspace's cycle,
        // which the gate no longer reads.
        Fixture noPeriod = fixture("gate_noperiod", PayrollPeriodStatus.OPEN);
        payrollLockRepository.save(PayrollLock.builder().month(9).year(2026).workspaceId(noPeriod.ws().getId())
                .profileId(noPeriod.profile().getId()).isLocked(true).lockedBy(noPeriod.admin().getId())
                .lockedAt(LocalDateTime.now()).build());
        Task a = newTask(noPeriod, noPeriod.editor().getId(), null);
        editOne(noPeriod.admin(), a, Map.of("value", 300, "version", 0)).andExpect(status().isOk());

        Fixture open = fixture("gate_open", PayrollPeriodStatus.OPEN);
        Task b = newTask(open, open.editor().getId(), open.period().getId());
        editOne(open.admin(), b, Map.of("value", 300, "version", 0)).andExpect(status().isOk());

        Fixture reverted = fixture("gate_reverted", PayrollPeriodStatus.OPEN);
        Payroll undone = paid(reverted, reverted.editor(), reverted.period(), Payroll.STATUS_REVERTED);
        undone.setRevertedAt(LocalDateTime.now());
        undone.setRevertedById(reverted.admin().getId());
        undone.setRevertReason("wrong amount");
        payrollRepository.save(undone);
        Task c = newTask(reverted, reverted.editor().getId(), reverted.period().getId());
        editOne(reverted.admin(), c, Map.of("value", 300, "version", 0)).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------------------------------------------------------

    record Fixture(Profile profile, Workspace ws, PayrollPeriod period, User admin, User editor, User other) {
    }

    private Fixture fixture(String tag, PayrollPeriodStatus periodStatus) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
        PayrollPeriod period = period(ws, tag, periodStatus);
        User admin = member(ws, tag + "_admin", WorkspaceRole.ADMIN);
        User editor = member(ws, tag + "_editor", WorkspaceRole.MEMBER);
        User other = member(ws, tag + "_other", WorkspaceRole.MEMBER);
        return new Fixture(profile, ws, period, admin, editor, other);
    }

    private PayrollPeriod period(Workspace ws, String tag, PayrollPeriodStatus status) {
        LocalDateTime now = LocalDateTime.now();
        return payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(ws.getId()).profileId(ws.getProfileId())
                .name(tag + " period").status(status)
                .lockedAt(status.isLockedOrClosed() ? now : null)
                .closedAt(status == PayrollPeriodStatus.CLOSED ? now : null)
                .build());
    }

    private User member(Workspace ws, String tag, WorkspaceRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private static Payroll paid(Fixture f, User editor, PayrollPeriod period, String status) {
        return Payroll.builder().userId(editor.getId()).payrollPeriodId(period.getId())
                .workspaceId(f.ws().getId()).profileId(f.profile().getId())
                .baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(status).paidAt(LocalDateTime.now()).build();
    }

    private Task newTask(Fixture f, String assigneeId, String payrollPeriodId) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(f.ws().getId())
                .profileId(f.profile().getId()).assigneeId(assigneeId).payrollPeriodId(payrollPeriodId)
                .status(assigneeId == null ? TaskStatusCatalog.WAITING_FOR_ASSIGN : TaskStatusCatalog.IN_PROGRESS)
                .value(new BigDecimal("100")).jobPriceUSD(new BigDecimal("10")).wageVND(new BigDecimal("100"))
                .exchangeRate(new BigDecimal("25300")).isArchived(false).isPenalized(false).version(0).build());
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private static Map<String, Object> item(Task task, int version) {
        return Map.of("taskId", task.getId(), "version", version);
    }

    private ResultActions editOne(User caller, Task task, Map<String, Object> body) throws Exception {
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId()).with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions editBulk(Fixture f, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + f.ws().getId() + "/tasks/bulk/update").with(csrf())
                .header("Authorization", bearer(f.admin())).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
