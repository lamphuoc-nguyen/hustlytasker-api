package xyz.hustlytasker.task.util;

import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Who may move a task where by hand — spec v2 §10 (Q6), R1, R6, switch T4, and the editor rules the product owner fixed
 * on 2026-10-03. Pure decisions over the task as loaded: no repository, no clock, the switch value comes in as an
 * argument, so the whole matrix (role × from × to × T4 × path) is pinned by {@code TaskTransitionGuardTest}.
 *
 * <ul>
 *   <li>{@link #ensureManualMoveAllowed} — the free status change (status menu, board drag, bulk, MCP
 *       {@code update_task_status}): every one of them goes through {@code TaskService.updateTaskStatus}, which asks here.</li>
 *   <li>{@link #ensureCanStart} / {@link #ensureCanSubmit} / {@link #ensureCanConfirmFix} — the guided buttons (Start,
 *       Submit, Confirm fix done). T4 does not lock them: they are how an editor keeps working while the agency locks
 *       the free moves (§10, §18.4).</li>
 *   <li>{@link #ensureCallerAllowed} — "may this role put a task in this status at all", for the review page's own
 *       buttons (approve &amp; send, confirm fix, Hoàn tất) and the access screen.</li>
 * </ul>
 */
@Component
public class TaskTransitionGuard {

    /**
     * Where a manual move comes from. Only a person acting on ONE task is an "explicit admin action" that may reopen a
     * closed task (R1): a bulk selection or an AI would reopen payroll-locked work as a side effect of a wider request.
     */
    public enum ManualPath {
        /** The status menu or a drag on the board — one task, one person. */
        SINGLE,
        /** The bulk bar (TaskBulkService). */
        BULK,
        /** An AI through MCP, under its token owner. */
        AI
    }

    /**
     * One free status change, as {@code updateTaskStatus} is about to write it.
     *
     * @param to             the target AFTER the C4 derivation (Đang đợi giao / Nhận task follow the assignee — except an
     *                       admin's Đang đợi giao on a task with an editor, which stays: the G4 return to the queue)
     * @param editorsLocked  switch T4 of the task's workspace; only consulted for a non-admin caller
     * @param clientLinkLive the client holds a working link to this task right now ({@link ClientLinkLookup}: a client
     *                       link neither revoked — by V7 or by hand — nor expired); only consulted for an admin moving the
     *                       task into A6/A7 (a move into A5 is a send, W3-A)
     */
    public record ManualMove(String callerUserId, WorkspaceRole callerRole, Task task, String to, boolean editorsLocked,
                             ManualPath path, boolean clientLinkLive) {
    }

    /** The area an editor works in (§10): Production and Internal review, in both directions. */
    static final Set<String> EDITOR_AREA = union(TaskStatusCatalog.PRODUCTION_GROUP, TaskStatusCatalog.INTERNAL_REVIEW_GROUP);

    /** Not started yet: the editor never pressed Start (§9.2 E1 is about exactly these). */
    static final Set<String> NOT_STARTED = Set.of(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.ASSIGNED_LEGACY);

    /** Guided Submit (§10 "Submit"): work in progress, the legacy link round, or a fixed internal round → A2. */
    public static final Set<String> SUBMIT_FROM = Set.of(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVISION,
            TaskStatusCatalog.REVIEW_A4);

    /** Guided Confirm fix done (V3/V6): A3 → A4 in the internal round, A6 → A7 in the client round. */
    public static final Map<String, String> FIX_TARGET = Map.of(
            TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A4,
            TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7);

    /** R6: statuses only an admin may put a task in — closing it (pay lock, cancel) or putting it in front of the client. */
    static final Set<String> ADMIN_ONLY_TARGETS = union(TaskStatusCatalog.TERMINAL, TaskStatusCatalog.CLIENT_REVIEW_GROUP);

    /** A6 / A7: the client asked for changes / the fix for the client is in — by hand only on a task the client holds. */
    static final Set<String> CLIENT_ROUNDS = Set.of(TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7);

    /**
     * Permissive transition validation. Always returns true in permissive mode: §10 "không có luật chặn cứng" — who may
     * make a move is decided by {@link #ensureManualMoveAllowed}, not by a diagram.
     */
    public boolean canTransition(String from, String to) {
        return true;
    }

    /**
     * Target-only check for the review page's buttons and the access screen:
     * 1. a non-admin can only act on their own assigned task (TASK_NOT_ASSIGNEE);
     * 2. a non-admin cannot put a task in a closed or client-review status — R6, A6/A7 included (TASK_ADMIN_ONLY_STATUS).
     * The review module's confirm-fix passes A4 for both of its edges (A3 → A4, A6 → A7): its A6 → A7 is the guided V6,
     * which stays the editor's — only the FREE move into A6/A7 is the admin's.
     */
    public void ensureCallerAllowed(String callerUserId, WorkspaceRole callerRole, Task task, String newStatus) {
        if (!TaskAccessGuard.isAdmin(callerRole)) {
            requireAssignee(callerUserId, task);
            if (ADMIN_ONLY_TARGETS.contains(newStatus)) {
                throw new AppException(ErrorCode.TASK_ADMIN_ONLY_STATUS);
            }
        }
    }

    /**
     * The free status change (§10, R6, R9, T4). An editor (any non-admin) may move only their own task, only between
     * Production and Internal review statuses, and never: into Hoàn tất, Đã huỷ or the client group (A5/A6/A7), out of a
     * closed or client-group task, out of Quá hạn (after Quá hạn the manager decides, §9.2), into A3 (closing a feedback
     * round is the admin's, V2), into A4 (that is Confirm fix done, with its side effects — from A3, or by way of any other
     * status), or from Nhận task straight into review (Start first — otherwise E1 means nothing). With T4 on, no free move
     * at all.
     *
     * <p>An admin moves freely (§10) except: a closed task reopens only by an explicit action on that one task (R1 — not
     * in bulk, not by an AI; from a closed task, bulk and AI may only cancel); and the client group is entered through
     * the send (§9.4), which creates the link and the "awaiting client" mark — a status written alone would show the
     * client nothing. A move into A5 is that send (W3-A: {@code updateTaskStatus} runs it through {@link ClientSender});
     * A6/A7 only on a task whose client link is live right now ({@link ManualMove#clientLinkLive}).
     *
     * <p>Not here, because they hold whoever moves: R9 (a cancelled task never jumps into review — restore first) and R4
     * (no editor, no working status) — {@code updateTaskStatus} checks those itself.
     */
    public void ensureManualMoveAllowed(ManualMove move) {
        Task task = move.task();
        String from = task.getStatus();
        String to = move.to();
        if (!TaskAccessGuard.isAdmin(move.callerRole())) {
            ensureEditorMove(move.callerUserId(), task, from, to, move.editorsLocked());
            return;
        }
        // R1: anything but staying put or cancelling reopens a closed task — Đã huỷ → Hoàn tất too (it un-archives the task
        // and counts it as completed pay). Bulk and AI may still cancel a closed task (the bulk delete, D-AF-21).
        boolean reopens = isClosed(task) && !to.equals(from) && !TaskStatusCatalog.CANCELLED_ANY.contains(to);
        if (reopens && move.path() != ManualPath.SINGLE) {
            throw new AppException(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY);
        }
        // W3-A: A5 is not refused here — the admin's move into A5 IS a send (§9.4), run by updateTaskStatus through the
        // review module's send chain (ClientSender), which refuses only when there is nothing to send. A6/A7 are the
        // client's own rounds: by hand only on a task whose client link is live.
        if (CLIENT_ROUNDS.contains(to) && !to.equals(from) && !move.clientLinkLive()) {
            throw new AppException(ErrorCode.TASK_CLIENT_REVIEW_SEND_REQUIRED);
        }
    }

    private static void ensureEditorMove(String callerUserId, Task task, String from, String to, boolean editorsLocked) {
        requireAssignee(callerUserId, task);
        if (editorsLocked) {
            throw new AppException(ErrorCode.TASK_STATUS_LOCKED_FOR_EDITORS);
        }
        // R6 + "only between Production and Internal review": closed and client-group tasks are the admin's, both ways.
        // A status outside every group (the unexplained 'HIDDEN' row, G5) is not the editor's either.
        if (isClosed(task) || !EDITOR_AREA.contains(from) || !EDITOR_AREA.contains(to)) {
            throw new AppException(ErrorCode.TASK_ADMIN_ONLY_STATUS);
        }
        if (TaskStatusCatalog.OVERDUE.equals(from)) {
            throw new AppException(ErrorCode.TASK_OVERDUE_MANAGER_DECIDES);
        }
        if (TaskStatusCatalog.REVIEW_A3.equals(to) && !TaskStatusCatalog.REVIEW_A3.equals(from)) {
            throw new AppException(ErrorCode.REVIEW_FEEDBACK_ADMIN_ONLY);
        }
        // A4 ("fixed") only through Confirm fix done, which resolves the round's notes and tells the manager — not from A3
        // directly, nor by a detour through Đang thực hiện / A2 / Revision.
        if (TaskStatusCatalog.REVIEW_A4.equals(to) && !TaskStatusCatalog.REVIEW_A4.equals(from)) {
            throw new AppException(ErrorCode.TASK_CONFIRM_FIX_REQUIRED);
        }
        // "Straight to A2" read with its reason: any review status skips Start the same way (Revision is the legacy link
        // submission, A4 a fixed round) — so the whole internal-review group waits for Start.
        if (NOT_STARTED.contains(from) && TaskStatusCatalog.INTERNAL_REVIEW_GROUP.contains(to)) {
            throw new AppException(ErrorCode.TASK_START_REQUIRED);
        }
    }

    /** Guided Start (G3): Nhận task / Đã nhận task → Đang thực hiện, by the task's editor only. */
    public void ensureCanStart(String callerUserId, Task task) {
        requireAssignee(callerUserId, task);
        if (isClosed(task)) {
            throw new AppException(isCancelledOrArchived(task) ? ErrorCode.TASK_ARCHIVED : ErrorCode.TASK_START_NOT_ALLOWED);
        }
        if (TaskStatusCatalog.OVERDUE.equals(task.getStatus())) {
            throw new AppException(ErrorCode.TASK_OVERDUE_MANAGER_DECIDES);
        }
        if (!NOT_STARTED.contains(task.getStatus())) {
            throw new AppException(ErrorCode.TASK_START_NOT_ALLOWED);
        }
    }

    /**
     * Guided Submit: Đang thực hiện / Revision / A4 → A2, by the task's editor or an admin. Not from Nhận task (Start
     * first) nor Quá hạn (the manager decides) — for an admin too: the button is the editor's flow, an admin who wants
     * to place the task anywhere has the status menu.
     */
    public void ensureCanSubmit(String callerUserId, WorkspaceRole callerRole, Task task) {
        if (!TaskAccessGuard.isAdmin(callerRole)) {
            requireAssignee(callerUserId, task);
        }
        String from = task.getStatus();
        if (isCancelledOrArchived(task)) {
            throw new AppException(ErrorCode.TASK_ARCHIVED);
        }
        if (NOT_STARTED.contains(from)) {
            throw new AppException(ErrorCode.TASK_START_REQUIRED);
        }
        if (TaskStatusCatalog.OVERDUE.equals(from)) {
            throw new AppException(ErrorCode.TASK_OVERDUE_MANAGER_DECIDES);
        }
        if (!SUBMIT_FROM.contains(from)) {
            throw new AppException(ErrorCode.TASK_SUBMIT_NOT_ALLOWED);
        }
        // R4: a submission is someone's work — an orphaned working status (no editor) has nobody to pay.
        if (task.getAssigneeId() == null) {
            throw new AppException(ErrorCode.TASK_ASSIGNEE_REQUIRED);
        }
    }

    /**
     * QA S3B-003 — a hand-in needs something to review. Asked on every path that puts the task's own editor into A2 (the
     * Submit button, the status menu, a drag, MCP), so the free move cannot skip what the button asks for.
     *
     * <p>The task has something when it carries a delivery link ({@code productLink}: the one this move brings, else the one
     * it already has) or work to review ({@link TaskSubmissionLookup}: an uploaded cut, or a frozen revision for a document).
     * Raw footage and the delivery folder are NOT a submission: they are the task's input and output folders. A manager's
     * free moves are not asked: they place a task anywhere (§10).
     *
     * @param requestedLink the link this move carries; null keeps the task's own, blank clears it
     * @param hasWorkToReview asked only when no usable link settles it
     */
    public void ensureHasSubmission(Task task, String requestedLink, java.util.function.BooleanSupplier hasWorkToReview) {
        String link = requestedLink != null ? requestedLink : task.getProductLink();
        if (isSubmissionLink(link) || hasWorkToReview.getAsBoolean()) {
            return;
        }
        throw new AppException(ErrorCode.TASK_SUBMISSION_REQUIRED);
    }

    /** A delivery link a manager can open: http(s) with a host (the rule of the handoff links). */
    public static boolean isSubmissionLink(String link) {
        if (link == null || link.isBlank()) {
            return false;
        }
        try {
            java.net.URI uri = new java.net.URI(link.strip());
            String scheme = uri.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) && uri.getHost() != null;
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    /** Guided Confirm fix done (V3/V6): A3 → A4, A6 → A7, by the task's editor or an admin. */
    public void ensureCanConfirmFix(String callerUserId, WorkspaceRole callerRole, Task task) {
        if (!TaskAccessGuard.isAdmin(callerRole)) {
            requireAssignee(callerUserId, task);
        }
        if (isCancelledOrArchived(task)) {
            throw new AppException(ErrorCode.TASK_ARCHIVED);
        }
        if (!FIX_TARGET.containsKey(task.getStatus())) {
            throw new AppException(ErrorCode.REVIEW_TASK_NOT_IN_FEEDBACK);
        }
    }

    /**
     * For a status catalogue shown to an editor (MCP {@code list_task_statuses}): may an editor pick this status as a
     * target at all, leaving aside the from-dependent rules (Start first, Quá hạn) and T4. Never A3 (the admin closes a
     * feedback round) nor A4 (Confirm fix done).
     */
    public static boolean editorMayTarget(String status) {
        return EDITOR_AREA.contains(status) && !TaskStatusCatalog.REVIEW_A3.equals(status)
                && !TaskStatusCatalog.REVIEW_A4.equals(status);
    }

    /** Hoàn tất / Đã huỷ (both spellings), or archived — R1's "closed". */
    public static boolean isClosed(Task task) {
        return TaskStatusCatalog.TERMINAL.contains(task.getStatus()) || Boolean.TRUE.equals(task.getIsArchived());
    }

    private static boolean isCancelledOrArchived(Task task) {
        return Boolean.TRUE.equals(task.getIsArchived()) || TaskStatusCatalog.CANCELLED_ANY.contains(task.getStatus());
    }

    private static void requireAssignee(String callerUserId, Task task) {
        if (task.getAssigneeId() == null || !task.getAssigneeId().equals(callerUserId)) {
            throw new AppException(ErrorCode.TASK_NOT_ASSIGNEE);
        }
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> all = new HashSet<>(a);
        all.addAll(b);
        return Set.copyOf(all);
    }
}
