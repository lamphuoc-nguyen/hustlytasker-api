package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.scheduler.TaskIdleReminderScheduler;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.AutomationSwitchesFixture;
import xyz.hustlytasker.tenant.dto.request.UpdateWorkspaceSettingsRequest;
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
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spec v2 §7.3 switch T5 "Remind when a task sits still" (W5-B) against real Postgres: AC43-AC46, T5a-T5i, R8, R12, plus
 * the V72 trigger that stamps {@code "statusChangedAt"} on real status changes only.
 *
 * <p>Time moves forward instead of being faked backwards: each test reads the entry time the trigger stamped and runs
 * {@code sweep(entered + N days)}. The sweep scans the WHOLE database, so every test makes its own users, workspace and
 * tasks and asserts only on those (a far-future sweep in one test can only stamp tasks of tests that already finished).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class TaskIdleReminderIntegrationTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private TaskIdleReminderScheduler scheduler;
    @Autowired private TaskIdleReminderRepository idleRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private WorkspaceSettingsService workspaceSettingsService;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private NotificationActionsService notificationActionsService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private org.springframework.transaction.support.TransactionTemplate transactionTemplate;
    @Autowired private xyz.hustlytasker.task.util.TaskStatusRecorder taskStatusRecorder;

    // ============================================================== fixtures

    private record Team(Workspace ws, User manager, User editor) {
    }

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("T5Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("T5Workspace_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    private User member(Workspace ws, WorkspaceRole role) {
        String username = "t5_" + UUID.randomUUID();
        User user = userRepository.save(User.builder().username(username).displayName("User " + username)
                .email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    /** A workspace with a manager (ADMIN, the assigner) and an editor; no settings row = every switch off (V70). */
    private Team newTeam() {
        Workspace ws = newWorkspace();
        return new Team(ws, member(ws, WorkspaceRole.ADMIN), member(ws, WorkspaceRole.MEMBER));
    }

    /** T5 on with the spec's default sub-items (all three on; 1 / 1 / 3 days), then {@code change}. */
    private void t5On(Workspace ws, Consumer<WorkspaceSettings> change) {
        AutomationSwitchesFixture.save(workspaceSettingsRepository, ws.getId(), s -> {
            s.setRemindWhenIdle(true);
            s.setIdleManagerReviewEnabled(true);
            s.setIdleManagerReviewDays(1);
            s.setIdleEditorFixEnabled(true);
            s.setIdleEditorFixDays(1);
            s.setIdleClientEnabled(true);
            s.setIdleClientDays(3);
            change.accept(s);
        });
    }

    private void t5On(Workspace ws) {
        t5On(ws, s -> {
        });
    }

    private Task newTask(Team team, String status, String clientReview) {
        return taskRepository.save(Task.builder()
                .title("Idle task " + UUID.randomUUID()).workspaceId(team.ws().getId())
                .status(status).clientReview(clientReview).deadline(LocalDateTime.now().plusDays(60))
                .assigneeId(team.editor().getId()).assignedById(team.manager().getId())
                .isArchived(false).isPenalized(false).version(0).build());
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    /** When the trigger says the task entered its current status — the clock the sweep compares with. */
    private LocalDateTime entered(Task task) {
        LocalDateTime at = reload(task).getStatusChangedAt();
        assertNotNull(at, "V72: every task has an entry time");
        return at;
    }

    private List<Notification> reminders(Task task) {
        return notificationRepository.findAll().stream()
                .filter(n -> task.getId().equals(n.getTaskId()) && n.getType() == NotificationType.TASK_IDLE_REMINDER)
                .toList();
    }

    private long reminders(Task task, User user) {
        return reminders(task).stream().filter(n -> n.getUserId().equals(user.getId())).count();
    }

    /** A real status write (any path ends in an UPDATE of status; the trigger does not care which). */
    private void moveTo(Task task, String status) {
        jdbcTemplate.update("UPDATE \"Task\" SET status = ?, version = version + 1 WHERE id = ?", status, task.getId());
    }

    // ============================================================== AC43 / AC44

    /** AC43 / T5a / T5g — 1 day at A2: the manager gets ONE reminder (app + email); the task itself is untouched. */
    @Test
    void ac43_afterOneDayAtA2TheManagerGetsOneReminder_andTheTaskIsNotChanged() {
        Team team = newTeam();
        t5On(team.ws());
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A2, null);
        LocalDateTime entered = entered(task);
        Task before = reload(task);

        assertEquals(0, scheduler.sweep(entered.plusHours(23)), "not a day yet");
        assertEquals(0, reminders(task).size());

        scheduler.sweep(entered.plusDays(1).plusMinutes(1));

        assertEquals(1, reminders(task, team.manager()));
        assertEquals(0, reminders(task, team.editor()), "A2 waits for the manager, not the editor");
        Notification row = reminders(task).get(0);
        assertEquals("Waiting for your review", row.getTitle());
        assertTrue(row.getBody().startsWith(task.getTitle() + " (" + team.ws().getName()
                + ") has been waiting for your review for 1 day (since "), row.getBody());
        assertTrue(row.getBody().endsWith("Status: Submitted for review."), row.getBody());
        assertNotNull(row.getEmailSentAt(), "App + email: the row went through the email gate");

        // T5g: reminder only — status, deadline, version (R7) and updatedAt (V72) as they were.
        Task after = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, after.getStatus());
        assertEquals(before.getDeadline(), after.getDeadline());
        assertEquals(before.getVersion(), after.getVersion());
        assertEquals(before.getUpdatedAt(), after.getUpdatedAt(), "the dedupe stamp is not an edit of the task");
        assertEquals(after.getStatusChangedAt(), after.getIdleRemindedForStatusAt(), "this entry is now reminded");
    }

    /** AC44 / T5f / R8 — three more days: no second reminder, also after the manager hard-deleted the first one. */
    @Test
    void ac44_noSecondReminderForTheSameEntry_evenAfterTheUserDeletesTheirNotifications() {
        Team team = newTeam();
        t5On(team.ws());
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A2, null);
        LocalDateTime entered = entered(task);

        scheduler.sweep(entered.plusDays(1).plusMinutes(1));
        scheduler.sweep(entered.plusDays(2));
        assertEquals(1, reminders(task, team.manager()));

        // The manager archives the reminder and clears the archive (a hard delete): nothing left to "dedupe" against.
        Notification row = reminders(task).get(0);
        notificationActionsService.archive(team.manager().getId(), row.getId());
        notificationActionsService.clearAllArchived(team.manager().getId());
        assertEquals(0, reminders(task).size());

        scheduler.sweep(entered.plusDays(4).plusMinutes(1));
        scheduler.sweep(entered.plusDays(30));

        assertEquals(0, reminders(task).size(), "the stamp is on the task, not in the notification rows");
    }

    // ============================================================== AC45 / AC46

    /** AC45 / T5c — 3 days at A5 waiting for the client: the manager is reminded (to chase the client), not before. */
    @Test
    void ac45_afterThreeDaysAtA5TheManagerIsRemindedToChaseTheClient() {
        Team team = newTeam();
        t5On(team.ws());
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        LocalDateTime entered = entered(task);

        scheduler.sweep(entered.plusDays(1).plusMinutes(1));
        scheduler.sweep(entered.plusDays(2).plusHours(23));
        assertEquals(0, reminders(task).size(), "the client threshold is 3 days, not the manager's 1");

        scheduler.sweep(entered.plusDays(3).plusMinutes(1));

        assertEquals(1, reminders(task, team.manager()));
        assertEquals(0, reminders(task, team.editor()));
        Notification row = reminders(task).get(0);
        assertEquals("Waiting for the client", row.getTitle());
        assertTrue(row.getBody().contains("waiting for the client's review for 3 days"), row.getBody());
        assertTrue(row.getBody().contains("follow up with the client"), row.getBody());
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(task).getStatus());
    }

    /** AC46 / T5d — T5 off (no row, or master off), or the sub-item off: no reminder however long the task sits still. */
    @Test
    void ac46_withT5OffOrTheSubItemOffNothingIsEverSent() {
        Team noRow = newTeam();
        Task a = newTask(noRow, TaskStatusCatalog.REVIEW_A2, null);

        Team masterOff = newTeam();
        t5On(masterOff.ws(), s -> s.setRemindWhenIdle(false));
        Task b = newTask(masterOff, TaskStatusCatalog.REVIEW_A3, null);

        Team subItemOff = newTeam();
        t5On(subItemOff.ws(), s -> s.setIdleManagerReviewEnabled(false));
        Task c = newTask(subItemOff, TaskStatusCatalog.REVIEW_A4, null);
        Task cApproved = newTask(subItemOff, TaskStatusCatalog.REVIEW_A5, "APPROVED"); // manager-review sub-item too

        scheduler.sweep(entered(c).plusDays(30));

        for (Task task : List.of(a, b, c, cApproved)) {
            assertEquals(0, reminders(task).size(), task.getStatus());
            assertNull(reload(task).getIdleRemindedForStatusAt(), "nothing claimed while off");
        }
    }

    // ============================================================== V75: counted from the switch-on (owner 2026-10-08)

    /**
     * Owner decision 2026-10-08 — switching T5 on never reminds about waits that started before: tasks idle for a week get
     * nothing on the next scan (no burst), and their first reminder N days after the switch-on, if still waiting. The text
     * still tells how long the task has really waited.
     */
    @Test
    void switchingT5OnSendsNothingForOldWaits_thenOneReminderNDaysAfterTheSwitchOn() {
        Team team = newTeam();
        Task review = newTask(team, TaskStatusCatalog.REVIEW_A2, null);
        Task client = newTask(team, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        Task fix = newTask(team, TaskStatusCatalog.REVIEW_A6, null);
        for (Task task : List.of(review, client, fix)) {
            backdateEntry(task, 7);
        }

        switchT5(team, true);
        LocalDateTime since = t5Since(team.ws());
        assertNotNull(since, "switched on: stamped");

        scheduler.sweep(TaskIdleReminderScheduler.now(java.time.Clock.systemDefaultZone()).plusMinutes(15));
        scheduler.sweep(since.plusHours(23));
        for (Task task : List.of(review, client, fix)) {
            assertEquals(0, reminders(task).size(), "a week idle, but T5 has been on for less than a day");
            assertNull(reload(task).getIdleRemindedForStatusAt());
        }

        scheduler.sweep(since.plusDays(1).plusMinutes(1));
        assertEquals(1, reminders(review, team.manager()));
        assertEquals(1, reminders(fix, team.editor()));
        assertEquals(0, reminders(client).size(), "the client threshold is 3 days from the switch-on");
        assertTrue(reminders(review).get(0).getBody().contains("has been waiting for your review for 8 days (since "),
                reminders(review).get(0).getBody());

        scheduler.sweep(since.plusDays(3).plusMinutes(1));
        scheduler.sweep(since.plusDays(10));
        assertEquals(1, reminders(review).size(), "once per wait");
        assertEquals(1, reminders(fix).size());
        assertEquals(1, reminders(client, team.manager()));
    }

    /** V75 — off clears the stamp, on again stamps it anew: no burst on the second switch-on either, then one reminder. */
    @Test
    void switchingT5OffAndOnAgainRestampsAndCountsTheWaitAfresh() {
        Team team = newTeam();
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A4, null);
        backdateEntry(task, 5);
        switchT5(team, true);
        LocalDateTime first = t5Since(team.ws());
        scheduler.sweep(first.plusDays(1).plusMinutes(1));
        assertEquals(1, reminders(task, team.manager()));

        switchT5(team, false);
        assertNull(t5Since(team.ws()), "off: no start");
        scheduler.sweep(first.plusDays(3));
        assertEquals(1, reminders(task).size(), "nothing while off");

        switchT5(team, true);
        LocalDateTime second = t5Since(team.ws());
        assertNotNull(second);
        assertTrue(second.isAfter(first), "on again: stamped anew");
        scheduler.sweep(second.plusMinutes(15));
        assertEquals(1, reminders(task).size(), "no burst when T5 comes back on");

        scheduler.sweep(second.plusDays(1).plusMinutes(1));
        assertEquals(2, reminders(task, team.manager()), "the wait counts afresh from the new switch-on");
        assertEquals(second, reload(task).getIdleRemindedForStatusAt());
    }

    // ============================================================== who: T5a-T5c

    /** T5b — A3 and A6 wait for the editor; a task with no editor reminds nobody. */
    @Test
    void t5b_editorFixRemindsTheEditor_andATaskWithoutEditorNobody() {
        Team team = newTeam();
        t5On(team.ws());
        Task internal = newTask(team, TaskStatusCatalog.REVIEW_A3, null);
        Task client = newTask(team, TaskStatusCatalog.REVIEW_A6, null);
        Task nobody = newTask(team, TaskStatusCatalog.REVIEW_A6, null);
        jdbcTemplate.update("UPDATE \"Task\" SET \"assigneeId\" = NULL WHERE id = ?", nobody.getId());

        scheduler.sweep(entered(client).plusDays(1).plusMinutes(1));

        assertEquals(1, reminders(internal, team.editor()));
        assertEquals(0, reminders(internal, team.manager()));
        assertEquals(1, reminders(client, team.editor()));
        assertEquals("Waiting for your fix", reminders(client).get(0).getTitle());
        assertTrue(reminders(client).get(0).getBody().endsWith("Status: Client requested changes."));
        assertEquals(0, reminders(nobody).size());
        assertNull(reload(nobody).getIdleRemindedForStatusAt(), "not claimed: there is nobody to remind");
    }

    /**
     * T5c, decision stated in the W5-B report — A5 the client already APPROVED waits for the manager's Completed: the
     * manager-review sub-item and threshold (1 day) apply, not the client's (3 days). An A5 still awaiting the client in the
     * same workspace is not due at that point.
     */
    @Test
    void t5c_a5ApprovedByTheClientUsesTheManagerReviewThreshold() {
        Team team = newTeam();
        t5On(team.ws());
        Task approved = newTask(team, TaskStatusCatalog.REVIEW_A5, "APPROVED");
        Task awaiting = newTask(team, TaskStatusCatalog.REVIEW_A5, "AWAITING");

        scheduler.sweep(entered(awaiting).plusDays(1).plusMinutes(1));

        assertEquals(1, reminders(approved, team.manager()));
        Notification row = reminders(approved).get(0);
        assertEquals("Client approved, waiting for you", row.getTitle());
        assertTrue(row.getBody().startsWith("The client approved "), row.getBody());
        assertTrue(row.getBody().contains("mark it Completed"), row.getBody());
        assertEquals(0, reminders(awaiting).size());
    }

    /**
     * T5c / 11-G2 (W5 review fix) — the manager's wait at an answered A5 counts from the ANSWER (V74 "clientAnsweredAt"),
     * not from the A5 entry. An A5 that sat 2 days with the client and is then approved on /r/ is past the manager's 1-day
     * threshold if counted from the entry; the manager, just told "the client approved vN" (11-9), must not get a second
     * notice within 15 minutes. Reminded once the manager has really waited a day.
     */
    @Test
    void t5c_anApprovalAfterTheThresholdCountsTheManagersWaitFromTheAnswer() {
        Team team = newTeam();
        t5On(team.ws());
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        backdateEntry(task, 2);
        taskRepository.settleGuestClientReview(task.getId(), "APPROVED", TaskStatusCatalog.TERMINAL);
        LocalDateTime answered = answered(task);
        assertTrue(answered.isAfter(entered(task).plusDays(1)), "the answer came 2 days after the A5 entry");

        scheduler.sweep(answered.plusMinutes(15));
        assertEquals(0, reminders(task).size(), "the manager has waited 15 minutes, not 2 days");

        scheduler.sweep(answered.plusDays(1).plusMinutes(1));

        assertEquals(1, reminders(task, team.manager()));
        Notification row = reminders(task).get(0);
        assertEquals("Client approved, waiting for you", row.getTitle());
        assertTrue(row.getBody().contains("It has been waiting for you for 1 day (since "), row.getBody());
        assertEquals(answered, reload(task).getIdleRemindedForStatusAt(), "the wait from the answer is the one reminded");

        scheduler.sweep(answered.plusDays(5));
        assertEquals(1, reminders(task).size(), "once per wait");
    }

    /**
     * T5c (W5 review fix, result 2) — the 3-day "waiting for the client" reminder already went out; the client approves on
     * day 4. The answer starts a new wait (the manager's), so it is reminded once more after the manager-review threshold —
     * before the fix both rules shared the A5 entry as their dedupe stamp and the answer was never reminded.
     */
    @Test
    void t5c_theAnswerAfterAClientReminderIsANewWait() {
        Team team = newTeam();
        t5On(team.ws());
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        backdateEntry(task, 4);
        backdateT5(team.ws(), 4); // T5 has been on all along (V75 counts from the switch-on otherwise)
        scheduler.sweep(entered(task).plusDays(3).plusMinutes(1));
        assertEquals(1, reminders(task, team.manager()));
        assertEquals("Waiting for the client", reminders(task).get(0).getTitle());

        taskRepository.settleGuestClientReview(task.getId(), "APPROVED", TaskStatusCatalog.TERMINAL);
        LocalDateTime answered = answered(task);
        scheduler.sweep(answered.plusHours(23));
        assertEquals(1, reminders(task).size(), "the manager's own wait is not a day old yet");

        scheduler.sweep(answered.plusDays(1).plusMinutes(1));

        assertEquals(2, reminders(task, team.manager()));
        assertTrue(reminders(task).stream().anyMatch(n -> "Client approved, waiting for you".equals(n.getTitle())));
    }

    /** V74 — "clientAnsweredAt" moves when clientReview becomes APPROVED / CHANGES, and on nothing else. */
    @Test
    void theTriggerStampsClientAnsweredAtOnAnAnswerOnly() {
        Team team = newTeam();
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        assertNull(answered(task), "AWAITING is no answer");

        taskRepository.settleGuestClientReview(task.getId(), "CHANGES", TaskStatusCatalog.TERMINAL);
        LocalDateTime changes = answered(task);
        assertNotNull(changes);
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'CHANGES', title = 'renamed' WHERE id = ?", task.getId());
        assertEquals(changes, answered(task), "the same answer written again is no new answer");
        Task loaded = reload(task);
        loaded.setNotesEn("a whole-entity save");
        taskRepository.saveAndFlush(loaded);
        assertEquals(changes, answered(task));

        taskRepository.settleGuestClientReview(task.getId(), "APPROVED", TaskStatusCatalog.TERMINAL);
        assertTrue(answered(task).isAfter(changes), "a new answer is stamped anew");
    }

    /** Moves the task's entry into its status {@code days} back (the trigger only stamps on a status write). */
    private void backdateEntry(Task task, int days) {
        jdbcTemplate.update("UPDATE \"Task\" SET \"statusChangedAt\" = \"statusChangedAt\" - make_interval(days => ?) "
                + "WHERE id = ?", days, task.getId());
    }

    /** Moves the workspace's "T5 on since" stamp {@code days} back: T5 was switched on that much earlier. */
    private void backdateT5(Workspace ws, int days) {
        jdbcTemplate.update("UPDATE \"WorkspaceSettings\" SET \"remindWhenIdleSince\" = \"remindWhenIdleSince\" "
                + "- make_interval(days => ?) WHERE \"workspaceId\" = ?", days, ws.getId());
    }

    /** V75: when T5 was last switched on in {@code ws} (null while it is off). */
    private LocalDateTime t5Since(Workspace ws) {
        return workspaceSettingsRepository.findById(ws.getId()).map(WorkspaceSettings::getRemindWhenIdleSince).orElse(null);
    }

    /** The admin's save on the Media &amp; workflow screen — the real path that stamps T5's start. */
    private void switchT5(Team team, boolean on) {
        workspaceSettingsService.update(team.manager().getId(), team.ws().getId(),
                UpdateWorkspaceSettingsRequest.builder().remindWhenIdle(on).build());
    }

    private LocalDateTime answered(Task task) {
        return jdbcTemplate.queryForObject("SELECT \"clientAnsweredAt\" FROM \"Task\" WHERE id = ?", LocalDateTime.class,
                task.getId());
    }

    /** T5i — the legacy Revision status is never reminded; nor a closed or an archived task. */
    @Test
    void t5i_revisionClosedAndArchivedTasksAreNeverReminded() {
        Team team = newTeam();
        t5On(team.ws());
        Task revision = newTask(team, TaskStatusCatalog.REVISION, null);
        Task completed = newTask(team, TaskStatusCatalog.COMPLETED, null);
        Task archived = newTask(team, TaskStatusCatalog.REVIEW_A2, null);
        jdbcTemplate.update("UPDATE \"Task\" SET \"isArchived\" = true WHERE id = ?", archived.getId());

        scheduler.sweep(entered(archived).plusDays(30));

        for (Task task : List.of(revision, completed, archived)) {
            assertEquals(0, reminders(task).size(), task.getStatus());
        }
    }

    // ============================================================== when: T5e/T5f/T5h, R12

    /** T5f — leaving the status and coming back is a new entry: the count restarts, and it is reminded once more. */
    @Test
    void t5f_leavingAndReEnteringRestartsTheCount() {
        Team team = newTeam();
        t5On(team.ws());
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A2, null);
        LocalDateTime first = entered(task);
        scheduler.sweep(first.plusDays(1).plusMinutes(1));
        assertEquals(1, reminders(task, team.manager()));

        moveTo(task, TaskStatusCatalog.REVIEW_A3);
        moveTo(task, TaskStatusCatalog.REVIEW_A2);
        LocalDateTime second = entered(task);
        assertTrue(second.isAfter(first), "re-entry is stamped anew");
        assertNotEquals(second, reload(task).getIdleRemindedForStatusAt(), "the new entry is not reminded yet");

        scheduler.sweep(second.plusHours(12));
        assertEquals(1, reminders(task, team.manager()), "the count restarted at the re-entry");

        scheduler.sweep(second.plusDays(1).plusMinutes(1));
        assertEquals(2, reminders(task, team.manager()), "one reminder per entry");
    }

    /** T5h — a changed day count applies from the next scan. */
    @Test
    void t5h_aChangedDayCountAppliesOnTheNextScan() {
        Team team = newTeam();
        t5On(team.ws(), s -> s.setIdleManagerReviewDays(3));
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A7, null);
        LocalDateTime now = entered(task).plusDays(1).plusMinutes(1);

        scheduler.sweep(now);
        assertEquals(0, reminders(task).size(), "3 days configured");

        t5On(team.ws(), s -> s.setIdleManagerReviewDays(1));
        scheduler.sweep(now);

        assertEquals(1, reminders(task, team.manager()));
        assertTrue(reminders(task).get(0).getBody().endsWith("Status: Client feedback fixed."));
    }

    /**
     * R12 / T5h — the switch turned off between the scan and the write: the claim re-reads it and refuses, nothing is sent
     * and nothing is stamped. Same for the sub-item, and for a day count raised in between.
     */
    @Test
    void r12_aSwitchTurnedOffBetweenTheScanAndTheWriteStopsTheReminder() {
        Team team = newTeam();
        t5On(team.ws());
        Task master = newTask(team, TaskStatusCatalog.REVIEW_A2, null);
        Task subItem = newTask(team, TaskStatusCatalog.REVIEW_A3, null);
        Task days = newTask(team, TaskStatusCatalog.REVIEW_A4, null);
        LocalDateTime now = entered(days).plusDays(1).plusMinutes(1);
        List<String> found = idleRepository.findDue(now, 10_000).stream().map(TaskIdleReminderRepository.Candidate::taskId).toList();
        assertTrue(found.containsAll(List.of(master.getId(), subItem.getId(), days.getId())), "all three were due at the scan");

        t5On(team.ws(), s -> s.setIdleEditorFixEnabled(false));
        assertTrue(idleRepository.claim(subItem.getId(), entered(subItem), now).isEmpty(), "sub-item off");
        t5On(team.ws(), s -> s.setIdleManagerReviewDays(2));
        assertTrue(idleRepository.claim(days.getId(), entered(days), now).isEmpty(), "threshold raised to 2 days");
        t5On(team.ws(), s -> s.setRemindWhenIdle(false));
        assertTrue(idleRepository.claim(master.getId(), entered(master), now).isEmpty(), "T5 off");
        scheduler.sweep(now);

        for (Task task : List.of(master, subItem, days)) {
            assertEquals(0, reminders(task).size());
            assertNull(reload(task).getIdleRemindedForStatusAt());
        }
    }

    /** R12 — and a claim for an entry that has since changed (the task moved and came back) is refused too. */
    @Test
    void r12_aClaimForAnOlderEntryIsRefused() {
        Team team = newTeam();
        t5On(team.ws());
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A2, null);
        LocalDateTime scanned = entered(task);
        moveTo(task, TaskStatusCatalog.REVIEW_A3);
        moveTo(task, TaskStatusCatalog.REVIEW_A2);

        assertTrue(idleRepository.claim(task.getId(), scanned, scanned.plusDays(1).plusMinutes(1)).isEmpty());
        assertEquals(0, reminders(task).size());
    }

    /** Only ACTIVE workspaces: a suspended (or trashed) workspace's tasks are not reminded. */
    @Test
    void aWorkspaceThatIsNotActiveIsSkipped() {
        Team team = newTeam();
        t5On(team.ws());
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A2, null);
        jdbcTemplate.update("UPDATE \"Workspace\" SET status = 'SUSPENDED' WHERE id = ?", team.ws().getId());

        scheduler.sweep(entered(task).plusDays(30));

        assertEquals(0, reminders(task).size());
        assertNull(reload(task).getIdleRemindedForStatusAt());
    }

    // ============================================================== V72 trigger + rollover

    /** V72 — "statusChangedAt" moves on a real status change only, whatever writes it (SQL, an entity save). */
    @Test
    void theTriggerStampsStatusChangedAtOnRealStatusChangesOnly() {
        Team team = newTeam();
        Task task = newTask(team, TaskStatusCatalog.IN_PROGRESS, null);
        LocalDateTime inserted = entered(task);

        jdbcTemplate.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.IN_PROGRESS, task.getId());
        assertEquals(inserted, entered(task), "same status written again: not a change");
        jdbcTemplate.update("UPDATE \"Task\" SET title = 'renamed', deadline = deadline + interval '1 day' WHERE id = ?",
                task.getId());
        assertEquals(inserted, entered(task), "other columns: not a status change");
        Task loaded = reload(task);
        loaded.setNotesEn("a whole-entity save, status unchanged");
        taskRepository.saveAndFlush(loaded);
        assertEquals(inserted, entered(task));

        moveTo(task, TaskStatusCatalog.REVIEW_A2);
        LocalDateTime moved = entered(task);
        assertTrue(moved.isAfter(inserted), "a real change is stamped");

        Task again = reload(task);
        again.setStatus(TaskStatusCatalog.REVIEW_A3);
        taskRepository.saveAndFlush(again);
        assertTrue(entered(task).isAfter(moved), "an entity save that changes the status is stamped too");
    }

    /**
     * Roll over was removed (payroll period round A, plan §2.7 / Q7), its history rows stay: a task named as the source of a
     * legacy rollover copy is never reminded — the copy carried the wait on and is reminded, once.
     */
    @Test
    void aLegacyRolledOverSourceIsNotReminded_onlyItsCopyIs() {
        Team team = newTeam();
        t5On(team.ws());
        Task source = newTask(team, TaskStatusCatalog.REVIEW_A7, null);
        Task copy = newTask(team, TaskStatusCatalog.REVIEW_A7, null);
        // The row the old rollover wrote for each copy (its history's first row, pointing back at the source).
        transactionTemplate.executeWithoutResult(tx -> taskStatusRecorder.changed(
                xyz.hustlytasker.task.util.TaskStatusChange.builder()
                        .taskId(copy.getId())
                        .from(null)
                        .to(copy.getStatus())
                        .trigger(xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger.ROLLOVER)
                        .actorType(xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType.USER)
                        .actorUserId(team.manager().getId())
                        .reason(xyz.hustlytasker.task.entity.TaskStatusHistory.REASON_ROLLED_OVER_FROM + source.getId())
                        .build()));

        LocalDateTime later = entered(copy).isAfter(entered(source)) ? entered(copy) : entered(source);
        scheduler.sweep(later.plusDays(1).plusMinutes(1));

        assertEquals(0, reminders(source).size(), "a rolled-over source is not reminded");
        assertEquals(1, reminders(copy, team.manager()), "the copy is reminded, once");
    }
}
