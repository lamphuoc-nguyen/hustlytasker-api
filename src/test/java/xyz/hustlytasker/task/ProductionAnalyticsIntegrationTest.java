package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Velox production analytics (VX-D25) against real Postgres: what is counted (each task once; cancelled left out), the
 * stage roll-up, on-time delivery from the status history, the review queue, overdue, per-person load, and filters.
 */
class ProductionAnalyticsIntegrationTest extends AbstractIntegrationTest {

    @Autowired private org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;
    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;

    private User member(Workspace ws, WorkspaceRole role, String name) {
        User user = userRepository.save(User.builder().username("pa_" + UUID.randomUUID()).displayName(name)
                .email("pa" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        if (role == WorkspaceRole.ADMIN) {
            xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), user.getId(), "VIEW_ANALYTICS");
        }
        return user;
    }

    private Client client(Profile profile, String name, Integer parentId) {
        return clientRepository.save(Client.builder().name(name).profileId(profile.getId()).parentId(parentId).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Task task(Workspace ws, String status, User assignee, Client client, LocalDateTime deadline) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(ws.getId()).status(status)
                .assigneeId(assignee == null ? null : assignee.getId()).clientId(client == null ? null : client.getId())
                .deadline(deadline).isArchived(false).version(0).build());
    }

    /** N81: the trigger stamps "completedAt" in UTC; a fixture names the moment in Vietnam wall time and stores its UTC value. */
    private static LocalDateTime utc(LocalDateTime vietnamWallTime) {
        return vietnamWallTime.atZone(xyz.hustlytasker.task.util.TaskDeadlines.ZONE)
                .withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime();
    }

    /**
     * VX-E17: complete a task the way the app does (the status menu clears its deadline) and check the DB trigger kept
     * the due date it had; then pin the completion time, which the trigger stamps as "now" in UTC, to the moment under
     * test ({@code when} is that UTC value).
     */
    private void completeAt(Task t, User admin, LocalDateTime when) throws Exception {
        LocalDateTime due = taskRepository.findById(t.getId()).orElseThrow().getDeadline();
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/v1/tasks/" + t.getId() + "/status")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                        .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion()))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"" + TaskStatusCatalog.COMPLETED + "\",\"version\":"
                                + taskRepository.findById(t.getId()).orElseThrow().getVersion() + "}"))
                .andExpect(status().isOk());
        Task done = taskRepository.findById(t.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertNull(done.getDeadline(), "completing clears the deadline (F04 D2)");
        org.junit.jupiter.api.Assertions.assertEquals(due, done.getDeadlineAtCompletion(), "the trigger kept the due date");
        org.junit.jupiter.api.Assertions.assertNotNull(done.getCompletedAt(), "the trigger stamped the completion");
        jdbcTemplate.update("UPDATE \"Task\" SET \"completedAt\" = ? WHERE id = ?", when, t.getId());
    }

    @Test
    void countsEachTaskOnceAndDeliveryOnTimeFromTheCompletionStamp() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("PA_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("PA_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN, "Admin");
        User an = member(ws, WorkspaceRole.MEMBER, "An Nguyen");
        User minh = member(ws, WorkspaceRole.MEMBER, "Minh Le");
        // C3 on: Minh's open task past its due date is counted overdue only under C3 (off by default since V70).
        workspaceSettingsRepository.save(WorkspaceSettings.builder().workspaceId(ws.getId()).markOverdueAndRemind(true).build());
        Client brand = client(profile, "Northstar", null);
        Client campaign = client(profile, "September campaign", brand.getId());
        Client other = client(profile, "Other brand", null);

        LocalDateTime sep10 = LocalDateTime.of(2026, 9, 10, 18, 0);
        LocalDateTime past = LocalDateTime.now().minusDays(2);
        LocalDateTime future = LocalDateTime.now().plusDays(5);
        // An: one on time, one late, one in internal review.
        Task onTime = task(ws, TaskStatusCatalog.IN_PROGRESS, an, campaign, sep10);
        completeAt(onTime, admin, utc(sep10.minusHours(3)));
        Task late = task(ws, TaskStatusCatalog.IN_PROGRESS, an, campaign, sep10);
        completeAt(late, admin, utc(sep10.plusDays(1)));
        task(ws, TaskStatusCatalog.REVIEW_A3, an, brand, future);
        // Minh: client review, and an open task past its due date.
        task(ws, TaskStatusCatalog.REVIEW_A5, minh, other, future);
        task(ws, TaskStatusCatalog.IN_PROGRESS, minh, other, past);
        // Nobody on it yet; and a cancelled one that must not count.
        task(ws, TaskStatusCatalog.WAITING_FOR_ASSIGN, null, brand, null);
        task(ws, TaskStatusCatalog.CANCELLED, an, brand, future);

        String base = "/api/v1/workspaces/" + ws.getId() + "/production-analytics";
        String auth = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks").value(6))
                .andExpect(jsonPath("$.data.completed").value(2))
                .andExpect(jsonPath("$.data.completedWithDueDate").value(2))
                .andExpect(jsonPath("$.data.onTimeCompleted").value(1))
                .andExpect(jsonPath("$.data.awaitingInternalReview").value(1))
                .andExpect(jsonPath("$.data.awaitingClientReview").value(1))
                .andExpect(jsonPath("$.data.overdue").value(1))
                .andExpect(jsonPath("$.data.pipeline.waiting").value(1))
                .andExpect(jsonPath("$.data.pipeline.inProgress").value(1))
                .andExpect(jsonPath("$.data.pipeline.completed").value(2))
                .andExpect(jsonPath("$.data.unassignedOpen").value(1))
                .andExpect(jsonPath("$.data.team[0].name").value("Minh Le"))
                .andExpect(jsonPath("$.data.team[0].open").value(2))
                .andExpect(jsonPath("$.data.team[0].overdue").value(1))
                .andExpect(jsonPath("$.data.team[1].completed").value(2));

        // A brand includes its campaigns; a member filter narrows to their tasks.
        mockMvc.perform(get(base).param("clientId", String.valueOf(brand.getId())).header("Authorization", auth))
                .andExpect(jsonPath("$.data.tasks").value(4));
        mockMvc.perform(get(base).param("assigneeId", minh.getId()).header("Authorization", auth))
                .andExpect(jsonPath("$.data.tasks").value(2));
        // Date range by due date: only the two deliveries due Sep 10 (the others are due later or dated today).
        mockMvc.perform(get(base).param("from", "2026-09-01").param("to", "2026-09-12").header("Authorization", auth))
                .andExpect(jsonPath("$.data.tasks").value(2))
                .andExpect(jsonPath("$.data.onTimeCompleted").value(1));
        mockMvc.perform(get(base).param("from", "2026-09-30").param("to", "2026-09-01").header("Authorization", auth))
                .andExpect(status().isBadRequest());

        // Reopening a completed task clears its stamp; it no longer counts as delivered at all.
        jdbcTemplate.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.IN_PROGRESS, late.getId());
        Task reopened = taskRepository.findById(late.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertNull(reopened.getCompletedAt());
        org.junit.jupiter.api.Assertions.assertNull(reopened.getDeadlineAtCompletion());
        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(jsonPath("$.data.completedWithDueDate").value(1))
                .andExpect(jsonPath("$.data.onTimeCompleted").value(1))
                .andExpect(jsonPath("$.data.timeZone").isNotEmpty());

        // D6: an Editor sees only their own three active tasks, never Minh's or the unassigned queue.
        String memberAuth = "Bearer " + jwtUtil.generateAccessToken(an.getId(), an.getRole().name(), an.getSessionVersion());
        mockMvc.perform(get(base).header("Authorization", memberAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks").value(3))
                .andExpect(jsonPath("$.data.team.length()").value(1));
    }

    /**
     * N81 (SQL audit 2026-10-29): the completion stamp is UTC. Since V108 the due date is a UTC moment too (an all-day one
     * is the end of its day in its zone), so the two compare directly and a delivery up to 7 hours late never looks on time.
     */
    @Test
    void onTimeComparesTheUtcCompletionStampInVietnamTime() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("PA_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("PA_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN, "Admin");
        User editor = member(ws, WorkspaceRole.MEMBER, "Editor");
        LocalDateTime sep10At18 = utc(LocalDateTime.of(2026, 9, 10, 18, 0));
        LocalDateTime sep10DateOnly = xyz.hustlytasker.task.util.TaskDeadlines.endOfDay(
                java.time.LocalDate.of(2026, 9, 10), xyz.hustlytasker.task.util.TaskDeadlines.ZONE);

        // Due 18:00 VN, done 14:00 UTC = 21:00 VN: late (counted on time before the fix).
        completeAt(task(ws, TaskStatusCatalog.IN_PROGRESS, editor, null, sep10At18), admin, LocalDateTime.of(2026, 9, 10, 14, 0));
        // Due 18:00 VN, done 11:00 UTC = 18:00 VN exactly: on time.
        completeAt(task(ws, TaskStatusCatalog.IN_PROGRESS, editor, null, sep10At18), admin, LocalDateTime.of(2026, 9, 10, 11, 0));
        // Due end of 10/09 VN, done 16:59:59 UTC = 23:59:59 VN: on time.
        completeAt(task(ws, TaskStatusCatalog.IN_PROGRESS, editor, null, sep10DateOnly), admin, LocalDateTime.of(2026, 9, 10, 16, 59, 59));
        // Due end of 10/09 VN, done 17:00 UTC = 00:00 VN on 11/09: late (counted on time before the fix).
        completeAt(task(ws, TaskStatusCatalog.IN_PROGRESS, editor, null, sep10DateOnly), admin, LocalDateTime.of(2026, 9, 10, 17, 0));

        String auth = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/production-analytics").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.completedWithDueDate").value(4))
                .andExpect(jsonPath("$.data.onTimeCompleted").value(2));
    }

    /**
     * Spec v2 §9.6/§13 (W2): "overdue" here is the same rule as a task's own flag (TaskDeadlines) — Quá hạn always; a
     * review-group task past its due instant while C3 is on (D2, AC23: counted in the overdue statistics, status unchanged);
     * a date-only due date is late only after that day ends. C3 off (AC27) leaves only the status Quá hạn — and C3 is off
     * for a workspace that never saved its settings (V70, owner decision 2026-10-04).
     */
    @Test
    void overdueCountsTheD2FlagAndFollowsSwitchC3() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("PA_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("PA_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN, "Admin");
        User editor = member(ws, WorkspaceRole.MEMBER, "Editor");
        LocalDateTime past = LocalDateTime.now().minusDays(2).withHour(10);
        task(ws, TaskStatusCatalog.REVIEW_A2, editor, null, past); // D2: flagged, counted
        task(ws, TaskStatusCatalog.OVERDUE, editor, null, past); // the status: always counted
        // Due "today" (date-only, 00:00:00): due at 23:59:59 tonight, so not late yet although its raw value has passed.
        // "Today" in the app's zone, not the JVM's: on a UTC runner after 17:00 the UTC date is already yesterday in VN.
        // V108: an all-day deadline is stored as the end of its day in its zone (UTC).
        task(ws, TaskStatusCatalog.IN_PROGRESS, editor, null, xyz.hustlytasker.task.util.TaskDeadlines.endOfDay(
                java.time.LocalDate.now(xyz.hustlytasker.task.util.TaskDeadlines.ZONE), xyz.hustlytasker.task.util.TaskDeadlines.ZONE));
        task(ws, TaskStatusCatalog.WAITING_FOR_ASSIGN, null, null, past); // the queue is never late

        String base = "/api/v1/workspaces/" + ws.getId() + "/production-analytics";
        String auth = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        // No settings row: C3 off by default (V70) — only the status Quá hạn counts.
        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.overdue").value(1))
                .andExpect(jsonPath("$.data.team[0].overdue").value(1));

        workspaceSettingsRepository.save(WorkspaceSettings.builder().workspaceId(ws.getId()).markOverdueAndRemind(true).build());
        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.overdue").value(2))
                .andExpect(jsonPath("$.data.team[0].overdue").value(2));

        workspaceSettingsRepository.save(WorkspaceSettings.builder().workspaceId(ws.getId()).markOverdueAndRemind(false).build());
        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.overdue").value(1))
                .andExpect(jsonPath("$.data.team[0].overdue").value(1));
    }
}
