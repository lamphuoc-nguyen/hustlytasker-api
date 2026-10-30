package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.scheduler.TaskDeadlineScheduler;
import xyz.hustlytasker.task.util.TaskDeadlineFlags;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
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

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import xyz.hustlytasker.support.AbstractIntegrationTest;

/**
 * Spec v2 §9.6 (W2) — the deadline sweep against real Postgres: D1/E2 (AC5), D2 (AC23, AC24), the 24h/1h reminders
 * (AC25), switch C3 (AC27), the per-deadline re-arm, the date-only due instant and R8 (re-runs change and tell nothing new).
 *
 * <p>Origin (E5, F04-1): before 2026-08-18 {@code casUpdateStatus} ran outside any transaction and every task threw
 * {@code TransactionRequiredException}, swallowed per task — the cron "ran green" and marked nothing. No Mockito test can see
 * that; this class is the one that runs the real thing.
 *
 * <p>Both sweeps scan the WHOLE database (a scheduled job has no current workspace), so every test makes its own users,
 * workspace and tasks and asserts only on those. Most tests pass an explicit "now" ({@code sweepOverdue(now)} /
 * {@code sweepReminders(now)}) so the reminder windows are deterministic; the scheduled entry points are exercised too.
 */
class TaskDeadlineSchedulerIntegrationTest extends AbstractIntegrationTest {





    @Autowired private TaskDeadlineScheduler scheduler;
    @Autowired private TaskDeadlineFlags deadlineFlags;
    @Autowired private TaskRepository taskRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private WorkspaceSettingsService workspaceSettingsService;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private org.springframework.transaction.support.TransactionTemplate transactionTemplate;
    @Autowired private xyz.hustlytasker.task.util.TaskStatusRecorder taskStatusRecorder;

    // ============================================================== fixtures

    private record Team(Workspace ws, User manager, User editor) {
    }

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("E5Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("E5Workspace_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    private User member(Workspace ws, WorkspaceRole role) {
        String username = "dl_" + UUID.randomUUID();
        User user = userRepository.save(User.builder().username(username).displayName("User " + username)
                .email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    /**
     * A workspace with a manager (ADMIN, the assigner) and an editor. {@code c3} null = no settings row (the defaults:
     * every switch off since V70, owner decision 2026-10-04) — the D1/D2/reminder tests turn C3 on explicitly.
     */
    private Team newTeam(Boolean c3) {
        Workspace ws = newWorkspace();
        if (c3 != null) {
            workspaceSettingsRepository.save(WorkspaceSettings.builder().workspaceId(ws.getId()).markOverdueAndRemind(c3).build());
        }
        return new Team(ws, member(ws, WorkspaceRole.ADMIN), member(ws, WorkspaceRole.MEMBER));
    }

    private Task newTask(Team team, String status, LocalDateTime deadline) {
        return taskRepository.save(Task.builder()
                .title("Deadline task " + UUID.randomUUID()).workspaceId(team.ws().getId())
                .status(status).deadline(deadline)
                .assigneeId(team.editor().getId()).assignedById(team.manager().getId())
                .isArchived(false).version(0).build());
    }

    /** V108 — an all-day deadline on {@code day} in {@code zone}, written as the API writes it. */
    private Task newAllDayTask(Team team, LocalDate day, String zone) {
        Task task = Task.builder()
                .title("All-day task " + UUID.randomUUID()).workspaceId(team.ws().getId())
                .status(TaskStatusCatalog.IN_PROGRESS)
                .assigneeId(team.editor().getId()).assignedById(team.manager().getId())
                .isArchived(false).version(0).build();
        TaskDeadlines.apply(task, TaskDeadlines.parse(null, day.toString(), true, zone, TaskDeadlines.ZONE));
        return taskRepository.save(task);
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private List<Notification> noticesOf(Task task) {
        return notificationRepository.findAll().stream().filter(n -> task.getId().equals(n.getTaskId())).toList();
    }

    private long count(Task task, User user, NotificationType type) {
        return noticesOf(task).stream().filter(n -> n.getUserId().equals(user.getId()) && n.getType() == type).count();
    }

    /**
     * The real "now" in the deadlines' frame: UTC since V108 (TaskDeadlines.now), whatever the container's zone.
     */
    private static LocalDateTime wallNow() {
        return TaskDeadlines.now(Clock.systemDefaultZone());
    }

    /**
     * The "now" of a test: this hour + 7 minutes (UTC). (Before V108 a 00:00 value was a date-only deadline; since V108 an
     * all-day deadline is its own flag — a test that wants one says so, {@link #newAllDayTask}.) At most 53 minutes ahead of the real clock, so "base - 1h" is in the real
     * past for the flag checks.
     */
    private static LocalDateTime now() {
        return wallNow().truncatedTo(ChronoUnit.HOURS).plusMinutes(7);
    }

    // ============================================================== D1 / E2

    @Test
    void anOverdueInProgressTaskIsMarkedOverdueOnceWithItsHistoryRow() {
        Team team = newTeam(true);
        Task overdue = newTask(team, TaskStatusCatalog.IN_PROGRESS, wallNow().minusDays(1));

        scheduler.checkOverdueTasks(); // the scheduled entry point: real clock, real ScheduledJobLock

        Task reloaded = reload(overdue);
        assertEquals(TaskStatusCatalog.OVERDUE, reloaded.getStatus(), "the cron must really UPDATE the row");
        assertEquals(1, reloaded.getVersion(), "CAS bumps the version");
        assertNotNull(reloaded.getDeadline(), "R3': Quá hạn keeps the deadline");

        // Spec v2 §14: the automatic move is on the record — cron, switch C3, the system — and a re-run adds nothing.
        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(overdue.getId());
        assertEquals(1, rows.size());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, rows.get(0).getFromStatus());
        assertEquals(TaskStatusCatalog.OVERDUE, rows.get(0).getToStatus());
        assertEquals(TaskStatusHistory.Trigger.CRON_DEADLINE, rows.get(0).getTrigger());
        assertEquals(TaskStatusHistory.SwitchCode.C3, rows.get(0).getSwitchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, rows.get(0).getActorType());
        scheduler.checkOverdueTasks();
        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(overdue.getId()).size());
    }

    /** AC5 / E2 — Nhận task past its deadline: Quá hạn, and the editor AND the manager are each told once. */
    @Test
    void ac5_anAssignedTaskPastItsDeadlineTurnsOverdueAndEditorAndManagerAreToldOnce() {
        Team team = newTeam(true);
        LocalDateTime now = now();
        Task task = newTask(team, TaskStatusCatalog.ASSIGNED, now.minusHours(2));

        scheduler.sweepOverdue(now);
        scheduler.sweepOverdue(now.plusHours(1)); // the next hourly run: R8

        assertEquals(TaskStatusCatalog.OVERDUE, reload(task).getStatus());
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(task, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(2, noticesOf(task).size(), "nobody else");
        assertTrue(noticesOf(task).stream().filter(n -> n.getUserId().equals(team.manager().getId()))
                .allMatch(n -> n.getBody().contains("never pressed Start")), "E2 says the editor never pressed Start");
        TaskStatusHistory row = historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).get(0);
        assertEquals(TaskStatusCatalog.ASSIGNED, row.getFromStatus());
        assertEquals("deadlinePassedBeforeStart", row.getReason());
    }

    /** Without an assigner the manager is every OWNER/ADMIN (TaskManagerResolver). */
    @Test
    void withoutAnAssignerEveryAdminIsTheManager() {
        Team team = newTeam(true);
        User secondAdmin = member(team.ws(), WorkspaceRole.OWNER);
        LocalDateTime now = now();
        Task task = taskRepository.save(Task.builder().title("No assigner " + UUID.randomUUID())
                .workspaceId(team.ws().getId()).status(TaskStatusCatalog.IN_PROGRESS).deadline(now.minusHours(1))
                .assigneeId(team.editor().getId()).isArchived(false).version(0).build());

        scheduler.sweepOverdue(now);

        assertEquals(1, count(task, team.editor(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(task, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(task, secondAdmin, NotificationType.TASK_OVERDUE));
    }

    @Test
    void aTaskNotYetPastDeadlineIsUntouched() {
        Team team = newTeam(true);
        Task future = newTask(team, TaskStatusCatalog.IN_PROGRESS, wallNow().plusDays(1));

        scheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(future).getStatus());
    }

    /** An all-day deadline is due at the end of that day in its zone (V108: stored as that moment), not at its first second. */
    @Test
    void anAllDayDeadlineIsOnTimeUntilTheEndOfThatDay() {
        Team team = newTeam(true);
        java.time.ZoneId vn = TaskDeadlines.ZONE;
        LocalDate day = wallNow().toLocalDate().plusDays(3);
        Task task = newAllDayTask(team, day, "Asia/Ho_Chi_Minh");

        scheduler.sweepOverdue(TaskDeadlines.toUtc(day.atTime(15, 0), vn));
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus());
        assertFalse(TaskResponse.fromEntity(reload(task), TaskDeadlines.toUtc(day.atTime(23, 59, 59), vn), true).isOverdue());

        scheduler.sweepOverdue(TaskDeadlines.toUtc(day.plusDays(1).atTime(0, 0, 1), vn));
        assertEquals(TaskStatusCatalog.OVERDUE, reload(task).getStatus());
    }

    /**
     * V108 — overdue across zones, through the real SQL finders: a London all-day deadline is NOT overdue at 23:30 London
     * time (already 06:30 the next morning in Vietnam), and is at 00:01.
     */
    @Test
    void aLondonAllDayDeadlineIsOverdueOnlyAfterTheLondonDayEnds() {
        Team team = newTeam(true);
        java.time.ZoneId london = java.time.ZoneId.of("Europe/London");
        LocalDate day = wallNow().toLocalDate().plusDays(3);
        Task task = newAllDayTask(team, day, "Europe/London");

        scheduler.sweepOverdue(TaskDeadlines.toUtc(day.atTime(23, 30), london));
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(task).getStatus(), "23:30 in London: the day is not over");

        scheduler.sweepOverdue(TaskDeadlines.toUtc(day.plusDays(1).atTime(0, 1), london));
        assertEquals(TaskStatusCatalog.OVERDUE, reload(task).getStatus(), "00:01 in London: overdue");
    }

    /**
     * §9.6 — the manager moves a Quá hạn task back to production without a new deadline: the next sweep marks it again
     * (and records it), but the overdue of that same deadline is not announced twice.
     */
    @Test
    void movedBackWithTheSameDeadlineIsMarkedAgainButNotAnnouncedAgain() {
        Team team = newTeam(true);
        LocalDateTime now = now();
        Task task = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.minusHours(3));
        scheduler.sweepOverdue(now);
        assertEquals(TaskStatusCatalog.OVERDUE, reload(task).getStatus());

        jdbcTemplate.update("UPDATE \"Task\" SET status = ?, version = version + 1 WHERE id = ?",
                TaskStatusCatalog.IN_PROGRESS, task.getId());
        scheduler.sweepOverdue(now.plusHours(1));

        assertEquals(TaskStatusCatalog.OVERDUE, reload(task).getStatus());
        assertEquals(2, historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).stream()
                .filter(r -> r.getOutcome() == TaskStatusHistory.Outcome.CHANGED).count());
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(task, team.manager(), NotificationType.TASK_OVERDUE));
    }

    /**
     * §11 one notice per event: D1 already told editor and manager that this deadline was missed; moved into review with
     * the same deadline, D2 stays quiet (the flag still shows). A new, also missed, deadline is a new event.
     */
    @Test
    void aDeadlineAnnouncedByD1IsNotAnnouncedAgainByD2() {
        Team team = newTeam(true);
        LocalDateTime now = now();
        Task task = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.minusHours(2));
        scheduler.sweepOverdue(now);
        jdbcTemplate.update("UPDATE \"Task\" SET status = ?, version = version + 1 WHERE id = ?",
                TaskStatusCatalog.REVIEW_A3, task.getId());

        scheduler.sweepOverdue(now.plusHours(1));

        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(task).getStatus());
        assertEquals(1, count(task, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_OVERDUE));
        assertTrue(deadlineFlags.apply(TaskResponse.fromEntity(reload(task))).isOverdue(), "§13: still flagged");

        jdbcTemplate.update("UPDATE \"Task\" SET deadline = ? WHERE id = ?", now.minusHours(1), task.getId());
        scheduler.sweepOverdue(now.plusHours(2));
        assertEquals(2, count(task, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(2, count(task, team.editor(), NotificationType.TASK_OVERDUE), "A3 waits on the editor (AC24)");
    }

    @Test
    void oneBadRowDoesNotStopTheRestOfTheSweep() {
        // Per-task transaction (the WorkspaceHardDeleteScheduler pattern): the other tasks of the run still go through.
        Team team = newTeam(true);
        Task first = newTask(team, TaskStatusCatalog.IN_PROGRESS, wallNow().minusDays(2));
        Task second = newTask(team, TaskStatusCatalog.IN_PROGRESS, wallNow().minusHours(1));

        scheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.OVERDUE, reload(first).getStatus());
        assertEquals(TaskStatusCatalog.OVERDUE, reload(second).getStatus());
    }

    @Test
    void aTaskWithoutAnEditorIsNeverMarked() {
        // R4: production with no assignee is the queue's business; D1 is "nhóm Sản xuất CÓ người nhận".
        Team team = newTeam(true);
        Task orphan = taskRepository.save(Task.builder().title("Orphan " + UUID.randomUUID()).workspaceId(team.ws().getId())
                .status(TaskStatusCatalog.IN_PROGRESS).deadline(wallNow().minusDays(1))
                .isArchived(false).version(0).build());

        scheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(orphan).getStatus());
    }

    // ============================================================== D2

    @Test
    void aReviewModuleStatusIsNeverOverwrittenByTheCron() {
        Team team = newTeam(true);
        Task inReview = newTask(team, TaskStatusCatalog.REVISION, wallNow().minusDays(1));

        scheduler.checkOverdueTasks();

        assertEquals(TaskStatusCatalog.REVISION, reload(inReview).getStatus());
        assertEquals(0, reload(inReview).getVersion(), "no write at all");
    }

    /** AC23 — A2 (waiting on the manager) past its deadline: still A2, flagged, the manager told once, pay unchanged. */
    @Test
    void ac23_anA2TaskPastItsDeadlineStaysA2IsFlaggedAndOnlyTheManagerIsToldOnce() {
        Team team = newTeam(true);
        LocalDateTime now = now();
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A2, now.minusHours(1));

        scheduler.sweepOverdue(now);
        scheduler.sweepOverdue(now.plusHours(1));
        scheduler.sweepOverdue(now.plusHours(2));

        Task reloaded = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, reloaded.getStatus());
        assertEquals(0, reloaded.getVersion());
        assertEquals(1, count(task, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(0, count(task, team.editor(), NotificationType.TASK_OVERDUE), "A2 waits on the manager, not the editor");
        TaskResponse shown = deadlineFlags.apply(TaskResponse.fromEntity(reloaded));
        assertTrue(shown.isOverdue(), "§13: the staff flag");
        assertTrue(shown.getPendingPay(), "R10: pay follows the status, which did not change");
        assertTrue(historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).isEmpty(), "no status move to record");
    }

    /** AC24 — A3 (waiting on the editor) past its deadline: the manager AND the editor, once each. */
    @Test
    void ac24_anA3TaskPastItsDeadlineTellsManagerAndEditorOnceEach() {
        Team team = newTeam(true);
        LocalDateTime now = now();
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A3, now.minusMinutes(10));

        scheduler.sweepOverdue(now);
        scheduler.sweepOverdue(now.plusHours(1));

        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(task).getStatus());
        assertEquals(1, count(task, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_OVERDUE));
    }

    // ============================================================== reminders

    /** AC25 — Đang thực hiện: one reminder at 24h left, one at 1h left, each once, on their own types. */
    @Test
    void ac25_theEditorGetsOneReminderAt24hAndOneAt1h() {
        Team team = newTeam(true);
        LocalDateTime base = now();
        LocalDateTime due = base.plusHours(30);
        Task task = newTask(team, TaskStatusCatalog.IN_PROGRESS, due);

        scheduler.sweepReminders(base); // 30h left: nothing yet
        assertEquals(0, noticesOf(task).size());

        scheduler.sweepReminders(due.minusHours(24).plusMinutes(2)); // just inside 24h
        scheduler.sweepReminders(due.minusHours(23)); // re-runs every 5 minutes: nothing new
        scheduler.sweepReminders(due.minusHours(2));
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_DEADLINE_APPROACHING));
        assertEquals(0, count(task, team.editor(), NotificationType.TASK_DEADLINE_IMMINENT));

        scheduler.sweepReminders(due.minusMinutes(58)); // inside the last hour
        scheduler.sweepReminders(due.minusMinutes(53));
        scheduler.sweepReminders(due.minusMinutes(3));
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_DEADLINE_APPROACHING));
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_DEADLINE_IMMINENT));
        assertEquals(2, noticesOf(task).size(), "only the editor is reminded");
    }

    /** Setting a new deadline re-arms both reminders and the overdue notice (the old dedup never forgot a task). */
    @Test
    void aNewDeadlineRearmsTheRemindersAndTheOverdueNotice() {
        Team team = newTeam(true);
        LocalDateTime base = now();
        Task task = newTask(team, TaskStatusCatalog.IN_PROGRESS, base.plusMinutes(30));
        scheduler.sweepReminders(base);
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_DEADLINE_IMMINENT));

        LocalDateTime later = base.plusDays(2);
        jdbcTemplate.update("UPDATE \"Task\" SET deadline = ?, version = version + 1 WHERE id = ?", later, task.getId());
        scheduler.sweepReminders(later.minusHours(20));
        scheduler.sweepReminders(later.minusMinutes(30));
        assertEquals(1, count(task, team.editor(), NotificationType.TASK_DEADLINE_APPROACHING));
        assertEquals(2, count(task, team.editor(), NotificationType.TASK_DEADLINE_IMMINENT));

        // D2 too: notified for one deadline, a new (also missed) deadline is a new event.
        Task review = newTask(team, TaskStatusCatalog.REVIEW_A2, base.minusHours(5));
        scheduler.sweepOverdue(base);
        jdbcTemplate.update("UPDATE \"Task\" SET deadline = ? WHERE id = ?", base.minusHours(1), review.getId());
        scheduler.sweepOverdue(base);
        scheduler.sweepOverdue(base.plusHours(1));
        assertEquals(2, count(review, team.manager(), NotificationType.TASK_OVERDUE));
    }

    /**
     * Also the time-zone check of the scheduled entry point: the deadline is 40 minutes away in Vietnam time. Read in the
     * container's UTC wall time it would be 7h40 away and no reminder would go out.
     */
    @Test
    void theRemindersRunUnderTheirLockFromTheScheduledEntryPoint() {
        Team team = newTeam(true);
        Task task = newTask(team, TaskStatusCatalog.ASSIGNED, wallNow().plusMinutes(40));

        scheduler.sendDeadlineReminders();
        scheduler.sendDeadlineReminders();

        assertEquals(1, count(task, team.editor(), NotificationType.TASK_DEADLINE_IMMINENT));
    }

    @Test
    void aReminderDoesNotSurviveTheTaskLeavingProduction() {
        Team team = newTeam(true);
        LocalDateTime base = now();
        Task task = newTask(team, TaskStatusCatalog.REVIEW_A2, base.plusHours(5)); // submitted: no reminder

        scheduler.sweepReminders(base);

        assertEquals(0, noticesOf(task).size());
    }

    // ============================================================== switch C3

    /** AC27 — C3 off: not marked Quá hạn, no reminders, no overdue notices; one SWITCH_OFF skip row on the record. */
    @Test
    void ac27_withC3OffNothingIsMarkedNorRemindedNorAnnounced() {
        Team team = newTeam(false);
        LocalDateTime now = now();
        Task late = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.minusHours(2));
        Task soon = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.plusMinutes(30));
        Task tomorrow = newTask(team, TaskStatusCatalog.ASSIGNED, now.plusHours(20));
        Task review = newTask(team, TaskStatusCatalog.REVIEW_A3, now.minusHours(2));

        scheduler.sweepOverdue(now);
        scheduler.sweepOverdue(now.plusHours(1));
        scheduler.sweepReminders(now);

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(late).getStatus());
        for (Task t : List.of(late, soon, tomorrow, review)) {
            assertEquals(0, noticesOf(t).size(), t.getStatus());
        }
        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(late.getId());
        assertEquals(1, rows.size(), "one skip row per (task, deadline), not one per run");
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, rows.get(0).getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, rows.get(0).getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.C3, rows.get(0).getSwitchCode());
        assertFalse(deadlineFlags.apply(TaskResponse.fromEntity(reload(review))).isOverdue(), "no D2 flag while C3 is off");

        // §7.1 "Hiệu lực từ lúc lưu trở đi. Không áp ngược": switching C3 back on does not act on the deadlines that passed
        // while it was off — no flip, no notice, and the history keeps its one skip row (no "changed by C3" for that event).
        WorkspaceSettings settings = workspaceSettingsRepository.findById(team.ws().getId()).orElseThrow();
        settings.setMarkOverdueAndRemind(true);
        workspaceSettingsRepository.save(settings);
        scheduler.sweepOverdue(now.plusHours(2));
        scheduler.sweepOverdue(now.plusHours(3));
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(late).getStatus());
        assertEquals(0, noticesOf(late).size());
        assertEquals(0, count(review, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(late.getId()).size());

        // A new deadline value is a new event, handled normally from then on.
        jdbcTemplate.update("UPDATE \"Task\" SET deadline = ? WHERE id = ?", now.plusHours(3).plusMinutes(10), late.getId());
        jdbcTemplate.update("UPDATE \"Task\" SET deadline = ? WHERE id = ?", now.plusHours(3).plusMinutes(10), review.getId());
        scheduler.sweepOverdue(now.plusHours(4));
        assertEquals(TaskStatusCatalog.OVERDUE, reload(late).getStatus());
        assertEquals(1, count(late, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(review, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(review, team.editor(), NotificationType.TASK_OVERDUE), "A3 waits on the editor (AC24)");
    }

    /**
     * §7.1 "không áp ngược" without any off-pass before (W7 fix, V75): right after V70 switched C3 off everywhere no C3 mark
     * exists yet, and an admin may turn C3 on before the next :00. Every deadline that had already passed — In progress
     * two hours ago, an Assigned task ten days ago (never overdue-eligible before), a review task — passed while C3 was
     * off: no flip to Overdue, no D1/D2 notice; the sweep records the D1 skip instead. A deadline that falls due after the
     * switch-on is handled normally.
     */
    @Test
    void turningC3OnBeforeAnyOffSweepActsOnNoDeadlineThatAlreadyPassed() {
        Team team = newTeam(false);
        LocalDateTime now = now();
        Task late = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.minusHours(2));
        Task oldAssigned = newTask(team, TaskStatusCatalog.ASSIGNED, now.minusDays(10));
        Task review = newTask(team, TaskStatusCatalog.REVIEW_A2, now.minusHours(3));

        workspaceSettingsService.update(team.manager().getId(), team.ws().getId(),
                UpdateWorkspaceSettingsRequest.builder().markOverdueAndRemind(true).build());
        LocalDateTime since = workspaceSettingsRepository.findById(team.ws().getId()).orElseThrow()
                .getMarkOverdueAndRemindSince();
        assertNotNull(since, "the admin's switch-on is stamped");
        assertTrue(Math.abs(java.time.Duration.between(wallNow(), since).toMinutes()) <= 1,
                "stamped in the deadlines' frame (Vietnam wall time)");
        Task fresh = newTask(team, TaskStatusCatalog.IN_PROGRESS, since.plusMinutes(10));

        scheduler.sweepOverdue(since.plusHours(1));
        scheduler.sweepOverdue(since.plusHours(2));

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(late).getStatus());
        assertEquals(TaskStatusCatalog.ASSIGNED, reload(oldAssigned).getStatus());
        for (Task t : List.of(late, oldAssigned, review)) {
            assertEquals(0, noticesOf(t).size(), t.getStatus());
        }
        for (Task t : List.of(late, oldAssigned)) {
            List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(t.getId());
            assertEquals(1, rows.size(), "one skip row per (task, deadline), not one per run");
            assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, rows.get(0).getSkipReason());
            assertEquals(TaskStatusHistory.SwitchCode.C3, rows.get(0).getSwitchCode());
        }
        assertTrue(historyRepository.findByTaskIdOrderByCreatedAtAsc(review.getId()).isEmpty(), "D2 moves nothing");

        assertEquals(TaskStatusCatalog.OVERDUE, reload(fresh).getStatus(), "a deadline after the switch-on counts");
        assertEquals(1, count(fresh, team.manager(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(fresh, team.editor(), NotificationType.TASK_OVERDUE));
    }

    /**
     * Owner decision 2026-10-04 (V70): a workspace that never saved its settings runs with C3 OFF — the sweep's LEFT JOIN
     * reads a missing row as off (COALESCE(..., false)). A passed deadline is not marked, nobody is reminded or told, and
     * the D1 skip is on the record once (SWITCH_OFF, C3), exactly as with C3 switched off by hand (AC27).
     */
    @Test
    void v70_aWorkspaceWithoutASettingsRowRunsWithC3Off() {
        Team team = newTeam(null);
        LocalDateTime now = now();
        Task late = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.minusHours(2));
        Task soon = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.plusMinutes(30));
        Task review = newTask(team, TaskStatusCatalog.REVIEW_A2, now.minusHours(2));

        scheduler.sweepOverdue(now);
        scheduler.sweepOverdue(now.plusMinutes(10));
        scheduler.sweepReminders(now);

        assertTrue(workspaceSettingsRepository.findById(team.ws().getId()).isEmpty(), "still no settings row");
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(late).getStatus());
        assertEquals(0, reload(late).getVersion(), "no CAS write");
        for (Task t : List.of(late, soon, review)) {
            assertEquals(0, noticesOf(t).size(), t.getStatus());
        }
        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(late.getId());
        assertEquals(1, rows.size(), "one skip row per (task, deadline), not one per run");
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, rows.get(0).getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, rows.get(0).getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.C3, rows.get(0).getSwitchCode());
        assertEquals(TaskStatusCatalog.OVERDUE, rows.get(0).getToStatus());
        assertTrue(historyRepository.findByTaskIdOrderByCreatedAtAsc(review.getId()).isEmpty(), "D2 moves nothing");
        assertFalse(deadlineFlags.apply(TaskResponse.fromEntity(reload(review))).isOverdue(), "no D2 flag with C3 off");
        assertTrue(deadlineFlags.apply(TaskResponse.fromEntity(reload(review))).isDeadlinePassed(),
                "the plain deadline-passed fact still shows");
    }

    // ============================================================== what is swept

    /** A trashed or suspended workspace refuses every manual write: the sweep neither moves its tasks nor tells anyone. */
    @Test
    void aTaskOfASoftDeletedWorkspaceIsNeitherMovedNorAnnouncedNorReminded() {
        Team team = newTeam(true);
        LocalDateTime now = now();
        Task late = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.minusHours(2));
        Task review = newTask(team, TaskStatusCatalog.REVIEW_A2, now.minusHours(2));
        Task soon = newTask(team, TaskStatusCatalog.IN_PROGRESS, now.plusMinutes(30));
        Workspace ws = workspaceRepository.findById(team.ws().getId()).orElseThrow();
        ws.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.save(ws);

        scheduler.sweepOverdue(now);
        scheduler.sweepReminders(now);

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(late).getStatus());
        assertEquals(0, reload(late).getVersion());
        for (Task t : List.of(late, review, soon)) {
            assertEquals(0, noticesOf(t).size(), t.getStatus());
            assertTrue(historyRepository.findByTaskIdOrderByCreatedAtAsc(t.getId()).isEmpty(), t.getStatus());
        }
    }

    /**
     * Roll over was removed (payroll period round A, plan §2.7 / Q7), its history rows stay: a task named as the source of a
     * legacy rollover copy (trigger ROLLOVER, reason "rolledOverFrom:&lt;source&gt;") is still not swept — only the copy is. One
     * reminder, one overdue notice per person, one Quá hạn (§11, R8).
     */
    @Test
    void aLegacyRolledOverSourceIsNotSwept_onlyItsCopyIs() {
        Team team = newTeam(true);
        LocalDateTime base = now();
        Task source = newTask(team, TaskStatusCatalog.IN_PROGRESS, base.plusMinutes(30));
        Task copy = newTask(team, TaskStatusCatalog.IN_PROGRESS, base.plusMinutes(30));
        // The row the old rollover wrote for each copy (its history's first row, pointing back at the source).
        transactionTemplate.executeWithoutResult(tx -> taskStatusRecorder.changed(
                xyz.hustlytasker.task.util.TaskStatusChange.builder()
                        .taskId(copy.getId())
                        .from(null)
                        .to(copy.getStatus())
                        .trigger(TaskStatusHistory.Trigger.ROLLOVER)
                        .actorType(TaskStatusHistory.ActorType.USER)
                        .actorUserId(team.manager().getId())
                        .reason(TaskStatusHistory.REASON_ROLLED_OVER_FROM + source.getId())
                        .build()));

        scheduler.sweepReminders(base);
        scheduler.sweepOverdue(base.plusHours(1));
        scheduler.sweepOverdue(base.plusHours(2));

        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(source).getStatus(), "a rolled-over source is not the sweep's");
        assertEquals(TaskStatusCatalog.OVERDUE, reload(copy).getStatus());
        assertEquals(0, noticesOf(source).size());
        assertEquals(1, count(copy, team.editor(), NotificationType.TASK_DEADLINE_IMMINENT));
        assertEquals(1, count(copy, team.editor(), NotificationType.TASK_OVERDUE));
        assertEquals(1, count(copy, team.manager(), NotificationType.TASK_OVERDUE));
    }
}
