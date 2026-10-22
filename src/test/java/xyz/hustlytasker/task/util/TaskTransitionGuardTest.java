package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskTransitionGuard.ManualMove;
import xyz.hustlytasker.task.util.TaskTransitionGuard.ManualPath;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The manual-move matrix of spec v2 §10 / R1 / R6 / T4 and the editor rules fixed by the product owner (2026-10-03):
 * role × from × to × T4 × path, plus the three guided buttons. The guard is pure, so every pair of statuses is tried —
 * a rule that only holds on the rows somebody thought of is not a rule.
 *
 * <p>Targets are what {@code updateTaskStatus} passes AFTER the C4 derivation, so "Đang đợi giao" and the legacy "Đã nhận
 * task" never arrive as a target for a task with an editor (they become "Nhận task").
 */
class TaskTransitionGuardTest {

    private static final String EDITOR = "editor-1";
    private static final String OTHER_EDITOR = "editor-2";
    private static final String ADMIN = "admin-1";

    private final TaskTransitionGuard guard = new TaskTransitionGuard();

    /** Every status a task can be in, legacy spellings included (old rows must still be guarded). */
    private static final List<String> FROMS = List.copyOf(new LinkedHashSet<>(List.of(
            TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.ASSIGNED_LEGACY, TaskStatusCatalog.IN_PROGRESS,
            TaskStatusCatalog.OVERDUE, TaskStatusCatalog.REVISION, TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A3,
            TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7,
            TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED, TaskStatusCatalog.CANCELLED_LEGACY)));

    /** Every target the guard can receive for a task with an editor. */
    private static final List<String> TOS = FROMS.stream()
            .filter(s -> !TaskStatusCatalog.ASSIGNED_LEGACY.equals(s) && !TaskStatusCatalog.CANCELLED_LEGACY.equals(s))
            .toList();

    private static final Set<String> CLOSED_OR_CLIENT = Set.of(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED,
            TaskStatusCatalog.CANCELLED_LEGACY, TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.REVIEW_A6,
            TaskStatusCatalog.REVIEW_A7);

    private static Task task(String status, String assigneeId) {
        return Task.builder().id("t1").assigneeId(assigneeId).status(status)
                .isArchived(TaskStatusCatalog.CANCELLED_ANY.contains(status)).build();
    }

    private static Task withClientMark(Task task, String clientReview) {
        task.setClientReview(clientReview);
        return task;
    }

    private static ManualMove editorMove(String from, String to, boolean t4) {
        return new ManualMove(EDITOR, WorkspaceRole.MEMBER, task(from, EDITOR), to, t4, ManualPath.SINGLE, false);
    }

    private static ManualMove adminMove(Task task, String to, ManualPath path) {
        return adminMove(task, to, path, false);
    }

    private static ManualMove adminMove(Task task, String to, ManualPath path, boolean clientLinkLive) {
        return new ManualMove(ADMIN, WorkspaceRole.ADMIN, task, to, false, path, clientLinkLive);
    }

    /** The refusal's code, or null when allowed. */
    private static ErrorCode refusal(Executable call) {
        try {
            call.execute();
            return null;
        } catch (AppException e) {
            return e.getErrorCode();
        } catch (Throwable t) {
            throw new AssertionError("unexpected " + t, t);
        }
    }

    private ErrorCode editor(String from, String to) {
        return refusal(() -> guard.ensureManualMoveAllowed(editorMove(from, to, false)));
    }

    // ============================================================================================ canTransition

    @Test
    void canTransitionIsPermissiveByDesign() {
        // §10 "không có luật chặn cứng": who may move is the guard's question, not a diagram's.
        assertTrue(guard.canTransition(TaskStatusCatalog.OVERDUE, TaskStatusCatalog.COMPLETED));
        assertTrue(guard.canTransition(null, TaskStatusCatalog.IN_PROGRESS));
    }

    // ============================================================================ ensureCallerAllowed (review buttons)

    @Test
    void adminMayPutAnyTaskInAnyStatus() {
        Task other = task(TaskStatusCatalog.IN_PROGRESS, EDITOR);
        assertDoesNotThrow(() -> guard.ensureCallerAllowed(ADMIN, WorkspaceRole.ADMIN, other, TaskStatusCatalog.COMPLETED));
        assertDoesNotThrow(() -> guard.ensureCallerAllowed("owner-1", WorkspaceRole.OWNER, other, TaskStatusCatalog.REVIEW_A5));
    }

    @Test
    void nonAdminCannotTouchSomeoneElsesOrAnUnassignedTask() {
        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, refusal(() -> guard.ensureCallerAllowed(OTHER_EDITOR, WorkspaceRole.MEMBER,
                task(TaskStatusCatalog.IN_PROGRESS, EDITOR), TaskStatusCatalog.IN_PROGRESS)));
        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, refusal(() -> guard.ensureCallerAllowed(EDITOR, WorkspaceRole.MEMBER,
                task(TaskStatusCatalog.IN_PROGRESS, null), TaskStatusCatalog.IN_PROGRESS)));
    }

    @Test
    void r6_theClosedAndClientStatusesAreAdminOnlyTargets_A6AndA7Included() {
        Task own = task(TaskStatusCatalog.IN_PROGRESS, EDITOR);
        for (String target : List.of(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED, TaskStatusCatalog.CANCELLED_LEGACY,
                TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7)) {
            assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS,
                    refusal(() -> guard.ensureCallerAllowed(EDITOR, WorkspaceRole.MEMBER, own, target)), target);
        }
        // The review page's Confirm fix done passes A4 for both of its edges (A3 → A4 and the guided A6 → A7).
        assertDoesNotThrow(() -> guard.ensureCallerAllowed(EDITOR, WorkspaceRole.MEMBER, own, TaskStatusCatalog.REVIEW_A4));
        assertDoesNotThrow(() -> guard.ensureCallerAllowed(EDITOR, WorkspaceRole.MEMBER, own, TaskStatusCatalog.REVISION));
    }

    // ===================================================================================== editor, T4 off (§10, R6)

    @Test
    void anEditorMovesOnlyTheirOwnTask() {
        for (String from : FROMS) {
            for (String to : TOS) {
                ManualMove someoneElses = new ManualMove(OTHER_EDITOR, WorkspaceRole.MEMBER, task(from, EDITOR), to, false,
                        ManualPath.SINGLE, false);
                assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, refusal(() -> guard.ensureManualMoveAllowed(someoneElses)), from + " → " + to);
                ManualMove pool = new ManualMove(EDITOR, WorkspaceRole.MEMBER, task(from, null), to, false, ManualPath.SINGLE,
                        false);
                assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, refusal(() -> guard.ensureManualMoveAllowed(pool)), from + " → " + to);
            }
        }
    }

    /** AC42 / R6: Hoàn tất, Đã huỷ, A5/A6/A7 — never an editor's target, from anywhere; and closed/client tasks never move. */
    @Test
    void ac42_anEditorNeverClosesATaskNorPutsItInFrontOfTheClient_norMovesOneThatIsClosedOrWithTheClient() {
        for (String from : FROMS) {
            for (String to : TOS) {
                if (CLOSED_OR_CLIENT.contains(to) || CLOSED_OR_CLIENT.contains(from)) {
                    assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS, editor(from, to), from + " → " + to);
                }
            }
        }
    }

    @Test
    void ac41_anEditorDragsTheirTaskBetweenInProgressAndA2BothWays() {
        assertNull(editor(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVIEW_A2));
        assertNull(editor(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.IN_PROGRESS));
    }

    @Test
    void afterQuaHanTheManagerDecides_theEditorCannotMoveItOut() {
        for (String to : TOS) {
            if (!CLOSED_OR_CLIENT.contains(to)) {
                assertEquals(ErrorCode.TASK_OVERDUE_MANAGER_DECIDES, editor(TaskStatusCatalog.OVERDUE, to), to);
            }
        }
        // Going INTO Quá hạn is still a production move (it only takes the task out of pending pay).
        assertNull(editor(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.OVERDUE));
    }

    @Test
    void closingAFeedbackRoundIsTheAdminsSoAnEditorNeverMovesIntoA3() {
        for (String from : List.of(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVISION,
                TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A4)) {
            assertEquals(ErrorCode.REVIEW_FEEDBACK_ADMIN_ONLY, editor(from, TaskStatusCatalog.REVIEW_A3), from);
        }
    }

    @Test
    void a3ToA4IsConfirmFixDoneNotAFreeMove_butTheEditorMayLeaveA3OtherwiseWithinTheArea() {
        assertEquals(ErrorCode.TASK_CONFIRM_FIX_REQUIRED, editor(TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A4));
        assertNull(editor(TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A2));
        assertNull(editor(TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.IN_PROGRESS));
    }

    /**
     * Decision "A3 → A4 by an editor goes through Confirm fix done": not by a detour either — A3 → Đang thực hiện / A2 /
     * Revision, then → A4 would land in "fixed" with the round's notes still open and nobody told. So no free move INTO A4
     * from anywhere; staying in A4 (a no-op) is fine.
     */
    @Test
    void anEditorNeverFreeMovesIntoA4_noDetourAroundConfirmFixDone() {
        for (String from : FROMS) {
            if (CLOSED_OR_CLIENT.contains(from) || TaskStatusCatalog.OVERDUE.equals(from)
                    || TaskStatusCatalog.REVIEW_A4.equals(from)) {
                continue;
            }
            assertEquals(ErrorCode.TASK_CONFIRM_FIX_REQUIRED, editor(from, TaskStatusCatalog.REVIEW_A4), from);
        }
        assertNull(editor(TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.REVIEW_A4));
        assertFalse(TaskTransitionGuard.editorMayTarget(TaskStatusCatalog.REVIEW_A4));
    }

    @Test
    void e1_anEditorWhoNeverPressedStartCannotPutTheTaskIntoReview() {
        for (String from : List.of(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.ASSIGNED_LEGACY)) {
            for (String to : List.of(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVISION)) {
                assertEquals(ErrorCode.TASK_START_REQUIRED, editor(from, to), from + " → " + to);
            }
            assertNull(editor(from, TaskStatusCatalog.IN_PROGRESS), "Start through the menu is still fine with T4 off");
        }
    }

    /**
     * The whole area at once: inside Production + Internal review, the only refusals are the four named rules above.
     * Everything else an editor may do with their own task.
     */
    @Test
    void insideTheAreaEverythingElseIsAllowed() {
        List<String> allowed = new ArrayList<>();
        for (String from : FROMS) {
            for (String to : TOS) {
                if (CLOSED_OR_CLIENT.contains(from) || CLOSED_OR_CLIENT.contains(to)
                        || TaskStatusCatalog.OVERDUE.equals(from)
                        || (TaskStatusCatalog.REVIEW_A3.equals(to) && !TaskStatusCatalog.REVIEW_A3.equals(from))
                        || (TaskStatusCatalog.REVIEW_A4.equals(to) && !TaskStatusCatalog.REVIEW_A4.equals(from))
                        || (TaskTransitionGuard.NOT_STARTED.contains(from) && TaskStatusCatalog.INTERNAL_REVIEW_GROUP.contains(to))) {
                    continue;
                }
                assertNull(editor(from, to), from + " → " + to);
                allowed.add(from + " → " + to);
            }
        }
        assertTrue(allowed.contains(TaskStatusCatalog.IN_PROGRESS + " → " + TaskStatusCatalog.REVISION));
        assertTrue(allowed.contains(TaskStatusCatalog.REVIEW_A4 + " → " + TaskStatusCatalog.REVIEW_A2));
    }

    // ==================================================================================================== T4

    @Test
    void ac40_withT4OnAnEditorChangesNoStatusAtAll() {
        for (String from : FROMS) {
            for (String to : TOS) {
                assertEquals(ErrorCode.TASK_STATUS_LOCKED_FOR_EDITORS,
                        refusal(() -> guard.ensureManualMoveAllowed(editorMove(from, to, true))), from + " → " + to);
            }
        }
    }

    @Test
    void t4NeverBindsAnAdmin() {
        Task task = task(TaskStatusCatalog.IN_PROGRESS, EDITOR);
        assertNull(refusal(() -> guard.ensureManualMoveAllowed(
                new ManualMove(ADMIN, WorkspaceRole.ADMIN, task, TaskStatusCatalog.REVIEW_A2, true, ManualPath.SINGLE, false))));
        assertNull(refusal(() -> guard.ensureManualMoveAllowed(
                new ManualMove("owner-1", WorkspaceRole.OWNER, task, TaskStatusCatalog.REVIEW_A3, true, ManualPath.BULK,
                        false))));
    }

    // ================================================================================================== admins

    @Test
    void adminsMoveFreelyBetweenOpenStatuses() {
        for (String from : FROMS) {
            if (CLOSED_OR_CLIENT.contains(from) && !TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains(from)) {
                continue;
            }
            for (String to : TOS) {
                // A6/A7 need a live link (above); A5 is a send and goes through (W3-A).
                if (TaskTransitionGuard.CLIENT_ROUNDS.contains(to) && !to.equals(from)) {
                    continue;
                }
                for (ManualPath path : ManualPath.values()) {
                    Task t = task(from, EDITOR);
                    assertNull(refusal(() -> guard.ensureManualMoveAllowed(adminMove(t, to, path))), from + " → " + to + " " + path);
                }
            }
        }
    }

    @Test
    void r1_aClosedTaskReopensOnlyByAnAdminsActionOnThatTask_notInBulkNorByAnAi() {
        for (String closed : List.of(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED, TaskStatusCatalog.CANCELLED_LEGACY)) {
            for (String to : List.of(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVIEW_A2)) {
                assertNull(refusal(() -> guard.ensureManualMoveAllowed(adminMove(task(closed, EDITOR), to, ManualPath.SINGLE))));
                assertEquals(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY,
                        refusal(() -> guard.ensureManualMoveAllowed(adminMove(task(closed, EDITOR), to, ManualPath.BULK))));
                assertEquals(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY,
                        refusal(() -> guard.ensureManualMoveAllowed(adminMove(task(closed, EDITOR), to, ManualPath.AI))));
            }
            // Cancelling is not a reopen (e.g. a bulk cancel of completed work), and neither is staying put.
            assertNull(refusal(() -> guard.ensureManualMoveAllowed(
                    adminMove(task(closed, EDITOR), TaskStatusCatalog.CANCELLED, ManualPath.BULK))));
            assertNull(refusal(() -> guard.ensureManualMoveAllowed(adminMove(task(closed, EDITOR), closed, ManualPath.AI))));
        }
    }

    /**
     * R1: Đã huỷ → Hoàn tất is "closed to closed" by name only — it un-archives the task and counts it as completed pay. So
     * it is a reopen: the admin's single explicit action, never a bulk selection or an AI.
     */
    @Test
    void r1_cancelledToCompletedIsAReopenToo() {
        for (String cancelled : List.of(TaskStatusCatalog.CANCELLED, TaskStatusCatalog.CANCELLED_LEGACY)) {
            for (ManualPath path : List.of(ManualPath.BULK, ManualPath.AI)) {
                assertEquals(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY, refusal(() -> guard.ensureManualMoveAllowed(
                        adminMove(task(cancelled, EDITOR), TaskStatusCatalog.COMPLETED, path))), cancelled + " " + path);
            }
            assertNull(refusal(() -> guard.ensureManualMoveAllowed(
                    adminMove(task(cancelled, EDITOR), TaskStatusCatalog.COMPLETED, ManualPath.SINGLE))));
        }
    }

    @Test
    void anAdminPutsATaskInTheClientsRoundsOnlyWhenItsClientLinkIsLive() {
        for (String from : List.of(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.IN_PROGRESS)) {
            for (String to : List.of(TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7)) {
                for (ManualPath path : ManualPath.values()) {
                    assertEquals(ErrorCode.TASK_CLIENT_REVIEW_SEND_REQUIRED,
                            refusal(() -> guard.ensureManualMoveAllowed(adminMove(task(from, EDITOR), to, path))), from + " → " + to);
                    assertNull(refusal(() -> guard.ensureManualMoveAllowed(adminMove(task(from, EDITOR), to, path, true))),
                            from + " → " + to + " with a live link");
                }
            }
        }
        // The "sent" mark alone is not a live link: a link the admin revoked on the Storage page, or one that expired,
        // leaves the mark set (only V7 clears it) — the guard goes by the link itself (ClientLinkLookup).
        for (String mark : List.of("AWAITING", "CHANGES", "APPROVED")) {
            assertEquals(ErrorCode.TASK_CLIENT_REVIEW_SEND_REQUIRED, refusal(() -> guard.ensureManualMoveAllowed(
                    adminMove(withClientMark(task(TaskStatusCatalog.REVIEW_A2, EDITOR), mark), TaskStatusCatalog.REVIEW_A7,
                            ManualPath.SINGLE))), mark);
        }
        // Moving within the client round on a legacy task without a link is "into" too; staying put is not.
        assertEquals(ErrorCode.TASK_CLIENT_REVIEW_SEND_REQUIRED, refusal(() -> guard.ensureManualMoveAllowed(
                adminMove(task(TaskStatusCatalog.REVIEW_A5, EDITOR), TaskStatusCatalog.REVIEW_A6, ManualPath.SINGLE))));
        assertNull(refusal(() -> guard.ensureManualMoveAllowed(
                adminMove(task(TaskStatusCatalog.REVIEW_A5, EDITOR), TaskStatusCatalog.REVIEW_A5, ManualPath.SINGLE))));
    }

    /**
     * W3-A (§9.4, item 4): an admin's move into A5 is a send — the guard lets it through on every manual path, live link
     * or not; TaskService runs the send chain (ClientSender), which refuses only when no cut has finished processing.
     * Editors never (R6, AC42), whatever the workspace's Extended editor permissions (that exception is the review page's
     * button only).
     */
    @Test
    void w3a_anAdminsMoveIntoA5IsLetThroughForTheSendChain_anEditorsNever() {
        for (String from : List.of(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.REVIEW_A7,
                TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVIEW_A6)) {
            for (ManualPath path : ManualPath.values()) {
                assertNull(refusal(() -> guard.ensureManualMoveAllowed(
                        adminMove(task(from, EDITOR), TaskStatusCatalog.REVIEW_A5, path))), from + " " + path);
            }
            assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS, refusal(() -> guard.ensureManualMoveAllowed(new ManualMove(EDITOR,
                    WorkspaceRole.MEMBER, task(from, EDITOR), TaskStatusCatalog.REVIEW_A5, false, ManualPath.SINGLE, true))),
                    from);
        }
    }

    // =========================================================================================== guided buttons

    @Test
    void startIsTheEditorsFromNhanTaskOnly() {
        assertNull(refusal(() -> guard.ensureCanStart(EDITOR, task(TaskStatusCatalog.ASSIGNED, EDITOR))));
        assertNull(refusal(() -> guard.ensureCanStart(EDITOR, task(TaskStatusCatalog.ASSIGNED_LEGACY, EDITOR))));
        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, refusal(() -> guard.ensureCanStart(ADMIN, task(TaskStatusCatalog.ASSIGNED, EDITOR))));
        assertEquals(ErrorCode.TASK_OVERDUE_MANAGER_DECIDES, refusal(() -> guard.ensureCanStart(EDITOR, task(TaskStatusCatalog.OVERDUE, EDITOR))));
        assertEquals(ErrorCode.TASK_ARCHIVED, refusal(() -> guard.ensureCanStart(EDITOR, task(TaskStatusCatalog.CANCELLED, EDITOR))));
        for (String from : List.of(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A5,
                TaskStatusCatalog.COMPLETED)) {
            assertEquals(ErrorCode.TASK_START_NOT_ALLOWED, refusal(() -> guard.ensureCanStart(EDITOR, task(from, EDITOR))), from);
        }
    }

    @Test
    void submitGoesFromWorkInProgressRevisionOrA4_forTheEditorOrAnAdmin() {
        for (String from : TaskTransitionGuard.SUBMIT_FROM) {
            assertNull(refusal(() -> guard.ensureCanSubmit(EDITOR, WorkspaceRole.MEMBER, task(from, EDITOR))), from);
            assertNull(refusal(() -> guard.ensureCanSubmit(ADMIN, WorkspaceRole.ADMIN, task(from, EDITOR))), from);
        }
        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, refusal(() ->
                guard.ensureCanSubmit(OTHER_EDITOR, WorkspaceRole.MEMBER, task(TaskStatusCatalog.IN_PROGRESS, EDITOR))));
        // E1: not from Nhận task; §9.2: not from Quá hạn — for an admin either (the menu is theirs).
        for (WorkspaceRole role : List.of(WorkspaceRole.MEMBER, WorkspaceRole.ADMIN)) {
            String caller = role == WorkspaceRole.ADMIN ? ADMIN : EDITOR;
            assertEquals(ErrorCode.TASK_START_REQUIRED,
                    refusal(() -> guard.ensureCanSubmit(caller, role, task(TaskStatusCatalog.ASSIGNED, EDITOR))));
            assertEquals(ErrorCode.TASK_OVERDUE_MANAGER_DECIDES,
                    refusal(() -> guard.ensureCanSubmit(caller, role, task(TaskStatusCatalog.OVERDUE, EDITOR))));
            assertEquals(ErrorCode.TASK_ARCHIVED,
                    refusal(() -> guard.ensureCanSubmit(caller, role, task(TaskStatusCatalog.CANCELLED, EDITOR))));
            for (String from : List.of(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A5,
                    TaskStatusCatalog.COMPLETED)) {
                assertEquals(ErrorCode.TASK_SUBMIT_NOT_ALLOWED, refusal(() -> guard.ensureCanSubmit(caller, role, task(from, EDITOR))), from);
            }
        }
        // R4: an orphaned working status has nobody to pay.
        assertEquals(ErrorCode.TASK_ASSIGNEE_REQUIRED, refusal(() ->
                guard.ensureCanSubmit(ADMIN, WorkspaceRole.ADMIN, task(TaskStatusCatalog.IN_PROGRESS, null))));
    }

    @Test
    void confirmFixDoneGoesFromA3OrA6_forTheEditorOrAnAdmin() {
        for (String from : List.of(TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A6)) {
            assertNull(refusal(() -> guard.ensureCanConfirmFix(EDITOR, WorkspaceRole.MEMBER, task(from, EDITOR))));
            assertNull(refusal(() -> guard.ensureCanConfirmFix(ADMIN, WorkspaceRole.ADMIN, task(from, EDITOR))));
        }
        assertEquals(TaskStatusCatalog.REVIEW_A4, TaskTransitionGuard.FIX_TARGET.get(TaskStatusCatalog.REVIEW_A3));
        assertEquals(TaskStatusCatalog.REVIEW_A7, TaskTransitionGuard.FIX_TARGET.get(TaskStatusCatalog.REVIEW_A6));
        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, refusal(() ->
                guard.ensureCanConfirmFix(OTHER_EDITOR, WorkspaceRole.MEMBER, task(TaskStatusCatalog.REVIEW_A3, EDITOR))));
        assertEquals(ErrorCode.REVIEW_TASK_NOT_IN_FEEDBACK, refusal(() ->
                guard.ensureCanConfirmFix(EDITOR, WorkspaceRole.MEMBER, task(TaskStatusCatalog.REVIEW_A2, EDITOR))));
        assertEquals(ErrorCode.TASK_ARCHIVED, refusal(() ->
                guard.ensureCanConfirmFix(EDITOR, WorkspaceRole.MEMBER, task(TaskStatusCatalog.CANCELLED, EDITOR))));
    }

    // ========================================================================================= MCP's catalogue

    /** list_task_statuses must not advertise to an editor a target the guard refuses from everywhere (and vice versa). */
    @Test
    void editorMayTargetIsExactlyTheTargetsSomeMoveAllows() {
        for (String to : TOS) {
            boolean someMoveAllows = FROMS.stream().anyMatch(from -> editor(from, to) == null && !from.equals(to));
            assertEquals(someMoveAllows, TaskTransitionGuard.editorMayTarget(to), to);
        }
    }

    // ===================================================================================== S3B-003: a hand-in needs work

    private static Task handedIn(String productLink) {
        return Task.builder().id("t-1").workspaceId("ws-1").status(TaskStatusCatalog.IN_PROGRESS).assigneeId(EDITOR)
                .productLink(productLink).fileLink("https://drive.example.com/delivery-folder").build();
    }

    @Test
    void s3b003_aWebLinkOrWorkToReviewIsASubmission() {
        assertDoesNotThrow(() -> guard.ensureHasSubmission(handedIn(null), "https://drive.example.com/cut", () -> false));
        // The task's own link, when the move brings none.
        assertDoesNotThrow(() -> guard.ensureHasSubmission(handedIn("https://drive.example.com/old"), null, () -> false));
        // Work to review settles it without a link; the lookup is not asked when a link already does.
        assertDoesNotThrow(() -> guard.ensureHasSubmission(handedIn(null), null, () -> true));
        assertDoesNotThrow(() -> guard.ensureHasSubmission(handedIn(null), "https://drive.example.com/cut", () -> {
            throw new AssertionError("the lookup must not run when a link settles it");
        }));
    }

    @Test
    void s3b003_theDeliveryFolderAndRawFootageAreNotASubmission_andNeitherIsAnythingThatIsNotAWebAddress() {
        // The task carries a delivery FOLDER (fileLink) here; it must not count.
        AppException none = assertThrows(AppException.class, () -> guard.ensureHasSubmission(handedIn(null), null, () -> false));
        assertEquals(ErrorCode.TASK_SUBMISSION_REQUIRED, none.getErrorCode());
        for (String junk : new String[] {"", "   ", "not a link", "javascript:alert(1)", "ftp://drive.example.com/cut", "https://"}) {
            AppException refused = assertThrows(AppException.class, () -> guard.ensureHasSubmission(handedIn(null), junk, () -> false),
                    "'" + junk + "' is not a submission");
            assertEquals(ErrorCode.TASK_SUBMISSION_REQUIRED, refused.getErrorCode());
        }
        // A blank link in the move clears the task's own: it brings nothing.
        assertThrows(AppException.class, () -> guard.ensureHasSubmission(handedIn("https://drive.example.com/old"), "", () -> false));
    }
}
