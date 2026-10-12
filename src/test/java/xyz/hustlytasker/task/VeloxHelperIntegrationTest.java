package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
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
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.availability.entity.ScheduleException;
import xyz.hustlytasker.availability.entity.ScheduleExceptionType;
import xyz.hustlytasker.availability.repository.ScheduleExceptionRepository;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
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

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AF Giai đoạn F6 (OPEN_ITEMS N48 (3), D-AF-26 + D-AF-27) — hai helper của màn Velox.
 *
 * <p>{@code last-task-note}: khớp {@code clientId} (client thuộc profile), chỉ trong workspace ACTIVE của profile mà caller là member, bỏ
 * task archived và ghi chú rỗng, mới nhất theo {@code createdAt} (AF-20: {@code updatedAt} không di chuyển).
 *
 * <p>{@code assignee-suggestion}: người mà đường giao việc sẽ nhận — MEMBER, không LOCKED, không rank D, không bận ở {@code deadline}; ít
 * task mở nhất, hoà theo {@code userId}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class VeloxHelperIntegrationTest {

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
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired MonthlyRankRepository monthlyRankRepository;
    @Autowired xyz.hustlytasker.payroll.repository.PayrollPeriodRepository payrollPeriodRepository;
    @Autowired ScheduleExceptionRepository scheduleExceptionRepository;
    @Autowired BillingProperties billingProperties;
    @Autowired PlanRepository planRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository subscriptionMemberRepository;

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";

    // ---------------------------------------------------------------------------------------------------------------
    // last-task-note
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void lastNoteIsTheNewestNoteOfThatClientAcrossTheWorkspacesTheCallerCanOpen() throws Exception {
        Profile profile = newProfile("note");
        User caller = newUser("note_admin", UserRole.USER);
        Workspace current = newWorkspace(profile, "note_current", WorkspaceStatus.ACTIVE);
        Workspace previousMonth = newWorkspace(profile, "note_prev", WorkspaceStatus.ACTIVE);
        Workspace notJoined = newWorkspace(profile, "note_notjoined", WorkspaceStatus.ACTIVE);
        Workspace trashed = newWorkspace(profile, "note_trashed", WorkspaceStatus.SOFT_DELETED);
        join(caller, current, WorkspaceRole.ADMIN);
        join(caller, previousMonth, WorkspaceRole.MEMBER);
        join(caller, trashed, WorkspaceRole.ADMIN);
        Client client = newClient(profile, "Jacob");
        Client otherClient = newClient(profile, "Other");

        LocalDateTime now = LocalDateTime.now().withNano(0);
        noteTask(current, client, "cũ ở tháng này", false, now.minusDays(5));
        Task expected = noteTask(previousMonth, client, "mới nhất nhìn thấy được", false, now.minusDays(1));
        noteTask(notJoined, client, "workspace không phải member", false, now);
        noteTask(trashed, client, "workspace trong thùng rác", false, now);
        noteTask(current, client, "task đã lưu trữ", true, now);
        noteTask(current, client, "   ", false, now);
        noteTask(current, otherClient, "client khác", false, now);

        lastNote(caller, current, client.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.note").value("mới nhất nhìn thấy được"))
                .andExpect(jsonPath("$.data.sourceTaskId").value(expected.getId()))
                .andExpect(jsonPath("$.data.sourceTitle").value(expected.getTitle()))
                .andExpect(jsonPath("$.data.sourceWorkspaceId").value(previousMonth.getId()))
                .andExpect(jsonPath("$.data.sourceClientName").value(client.getName()))
                .andExpect(jsonPath("$.data.sourceDate").value(now.minusDays(1).toLocalDate().toString()));
    }

    @Test
    void lastNoteRefusesAClientOfAnotherProfileAndReturnsNullWhenThereIsNothing() throws Exception {
        Profile profile = newProfile("note_edge");
        User caller = newUser("note_edge_admin", UserRole.USER);
        Workspace ws = newWorkspace(profile, "note_edge_ws", WorkspaceStatus.ACTIVE);
        join(caller, ws, WorkspaceRole.ADMIN);
        Client silent = newClient(profile, "Silent");
        Client foreign = newClient(newProfile("note_foreign"), "Foreign");

        lastNote(caller, ws, foreign.getId())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_CLIENT_INVALID.getCode()));
        lastNote(caller, ws, silent.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").doesNotExist());

        User member = newUser("note_edge_member", UserRole.USER);
        join(member, ws, WorkspaceRole.MEMBER);
        lastNote(member, ws, silent.getId())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // assignee-suggestion
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void suggestionIsTheAvailableMemberWithTheFewestOpenTasksTiesByUserId() throws Exception {
        Profile profile = newProfile("suggest");
        Workspace ws = newWorkspace(profile, "suggest_ws", WorkspaceStatus.ACTIVE);
        User caller = newUser("suggest_admin", UserRole.USER);
        join(caller, ws, WorkspaceRole.ADMIN);
        LocalDateTime deadline = LocalDate.now().plusDays(1).atTime(9, 30);

        User busiest = memberWithOpenTasks(ws, "suggest_busiest", 2);
        User tieOne = memberWithOpenTasks(ws, "suggest_tie1", 1);
        User tieTwo = memberWithOpenTasks(ws, "suggest_tie2", 1);
        // Task đã lưu trữ / đã xong / đã huỷ không tính là "mở".
        for (User u : List.of(tieOne, tieTwo)) {
            taskRepository.save(task(ws, u.getId(), TaskStatusCatalog.IN_PROGRESS).isArchived(true).build());
            taskRepository.save(task(ws, u.getId(), TaskStatusCatalog.COMPLETED).build());
            taskRepository.save(task(ws, u.getId(), TaskStatusCatalog.CANCELLED).build());
        }
        // Rảnh hơn nhưng đường giao việc sẽ từ chối ⇒ không được gợi ý.
        User locked = newUser("suggest_locked", UserRole.LOCKED);
        join(locked, ws, WorkspaceRole.MEMBER);
        User rankD = memberWithOpenTasks(ws, "suggest_rankd", 0);
        // Payroll period round A: the rank of the workspace's newest LOCKED/CLOSED period is the one the guard reads.
        xyz.hustlytasker.payroll.entity.PayrollPeriod graded = payrollPeriodRepository.save(
                xyz.hustlytasker.payroll.entity.PayrollPeriod.builder().workspaceId(ws.getId()).profileId(profile.getId())
                        .name("August 2026").status(xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.LOCKED)
                        .lockedAt(java.time.LocalDateTime.now()).build());
        monthlyRankRepository.save(MonthlyRank.builder().userId(rankD.getId()).payrollPeriodId(graded.getId())
                .workspaceId(ws.getId()).profileId(profile.getId())
                .totalTasks(1).totalPenalty(3).errorRate(1d).rank("D").build());
        User busyAtDeadline = memberWithOpenTasks(ws, "suggest_busy", 0);
        block(ws, busyAtDeadline, deadline);
        User anotherAdmin = newUser("suggest_admin2", UserRole.USER);
        join(anotherAdmin, ws, WorkspaceRole.ADMIN);
        User elsewhere = newUser("suggest_elsewhere", UserRole.USER);
        join(elsewhere, newWorkspace(profile, "suggest_other_ws", WorkspaceStatus.ACTIVE), WorkspaceRole.MEMBER);

        String expected = tieOne.getId().compareTo(tieTwo.getId()) < 0 ? tieOne.getId() : tieTwo.getId();
        suggestion(caller, ws, deadline)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(expected))
                .andExpect(jsonPath("$.data.openTaskCount").value(1));

        // Không có ai nhận được ⇒ null.
        Workspace empty = newWorkspace(profile, "suggest_empty", WorkspaceStatus.ACTIVE);
        join(caller, empty, WorkspaceRole.ADMIN);
        suggestion(caller, empty, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").doesNotExist());

        suggestion(busiest, ws, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // gói
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void bothHelpersFollowTheVeloxFeatureAndTheStaffLockButStillReadWhenGraced() throws Exception {
        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart(ENFORCED_SINCE);
        try {
            // LOCKED (không gói) ⇒ 1271.
            Tenant locked = tenant("velox_locked");
            lastNote(locked.admin(), locked.ws(), locked.client().getId())
                    .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_LOCKED.getCode()));
            suggestion(locked.admin(), locked.ws(), null)
                    .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_LOCKED.getCode()));

            // GRACE ⇒ đọc vẫn qua.
            Tenant graced = tenant("velox_grace");
            seedSubscription(graced.profile(), PlanCode.AGENCY, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(1));
            lastNote(graced.admin(), graced.ws(), graced.client().getId()).andExpect(status().isOk());
            suggestion(graced.admin(), graced.ws(), null).andExpect(status().isOk());

            // Gói thiếu VELOX ⇒ 1272. Mọi gói seed V17 đều có VELOX, nên sửa tạm hàng STUDIO rồi trả lại.
            Tenant studio = tenant("velox_studio");
            seedSubscription(studio.profile(), PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
            Plan plan = planRepository.findById(PlanCode.STUDIO).orElseThrow();
            List<String> features = new ArrayList<>(plan.getFeatures());
            try {
                List<String> withoutVelox = new ArrayList<>(features);
                withoutVelox.remove("VELOX");
                plan.setFeatures(withoutVelox);
                planRepository.saveAndFlush(plan);
                lastNote(studio.admin(), studio.ws(), studio.client().getId())
                        .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN.getCode()));
                suggestion(studio.admin(), studio.ws(), null)
                        .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN.getCode()));
            } finally {
                Plan restore = planRepository.findById(PlanCode.STUDIO).orElseThrow();
                restore.setFeatures(features);
                planRepository.saveAndFlush(restore);
            }
            lastNote(studio.admin(), studio.ws(), studio.client().getId()).andExpect(status().isOk());
        } finally {
            billingProperties.setEnforcementStart(original);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // fixtures
    // ---------------------------------------------------------------------------------------------------------------

    record Tenant(Profile profile, Workspace ws, User admin, Client client) {
    }

    private Tenant tenant(String tag) {
        Profile profile = newProfile(tag);
        Workspace ws = newWorkspace(profile, tag + "_ws", WorkspaceStatus.ACTIVE);
        User admin = newUser(tag + "_admin", UserRole.USER);
        join(admin, ws, WorkspaceRole.ADMIN);
        return new Tenant(profile, ws, admin, newClient(profile, tag + "_client"));
    }

    private Profile newProfile(String tag) {
        return profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
    }

    private Workspace newWorkspace(Profile profile, String tag, WorkspaceStatus status) {
        return workspaceRepository.save(Workspace.builder().name(tag + "_" + UUID.randomUUID())
                .profileId(profile.getId()).status(status)
                .deletedAt(status == WorkspaceStatus.SOFT_DELETED ? LocalDateTime.now() : null).build());
    }

    private User newUser(String tag, UserRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(role).sessionVersion(0).emailVerified(true).build());
    }

    private void join(User user, Workspace ws, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }

    private Client newClient(Profile profile, String name) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID().toString().substring(0, 4))
                .profileId(profile.getId()).status("ACTIVE").updatedAt(LocalDateTime.now()).build());
    }

    private Task.TaskBuilder task(Workspace ws, String assigneeId, String status) {
        return Task.builder().title("T_" + UUID.randomUUID()).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assigneeId).status(status).isArchived(false).isPenalized(false).version(0);
    }

    private Task noteTask(Workspace ws, Client client, String note, boolean archived, LocalDateTime createdAt) {
        Task saved = taskRepository.save(task(ws, null, TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .clientId(client.getId()).notesVi(note).isArchived(archived).build());
        // @CreatedDate luôn ghi "bây giờ" lúc insert — đặt lại bằng SQL để thứ tự là thứ test chọn.
        jdbcTemplate.update("UPDATE \"Task\" SET \"createdAt\" = ? WHERE id = ?", createdAt, saved.getId());
        return saved;
    }

    private User memberWithOpenTasks(Workspace ws, String tag, int openTasks) {
        User user = newUser(tag, UserRole.USER);
        join(user, ws, WorkspaceRole.MEMBER);
        for (int i = 0; i < openTasks; i++) {
            taskRepository.save(task(ws, user.getId(), TaskStatusCatalog.IN_PROGRESS).build());
        }
        return user;
    }

    private void block(Workspace ws, User user, LocalDateTime at) {
        ScheduleException ex = new ScheduleException();
        ex.setId(UUID.randomUUID().toString());
        ex.setWorkspaceId(ws.getId());
        ex.setUserId(user.getId());
        ex.setProfileId(ws.getProfileId());
        ex.setDate(at.toLocalDate().atStartOfDay());
        ex.setStartTime("09:00");
        ex.setEndTime("10:00");
        ex.setType(ScheduleExceptionType.BLOCK);
        ex.setTimezone(ZoneId.systemDefault().getId());
        scheduleExceptionRepository.save(ex);
    }

    private void seedSubscription(Profile profile, PlanCode plan, SubscriptionStatus status, LocalDateTime periodEnd) {
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profile.getId()).planCode(plan).status(status).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(periodEnd.minusMonths(1)).currentPeriodEnd(periodEnd).build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(profile.getId()).addedAt(LocalDateTime.now()).build());
    }

    private ResultActions lastNote(User caller, Workspace ws, Integer clientId) throws Exception {
        return mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/clients/" + clientId + "/last-task-note")
                .header("Authorization", bearer(caller)));
    }

    private ResultActions suggestion(User caller, Workspace ws, LocalDateTime deadline) throws Exception {
        var request = get("/api/v1/workspaces/" + ws.getId() + "/assignee-suggestion").header("Authorization", bearer(caller));
        if (deadline != null) {
            request.param("deadline", deadline.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        }
        return mockMvc.perform(request);
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
