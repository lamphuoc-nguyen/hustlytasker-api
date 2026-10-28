package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.entity.WorkspaceSettings;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Status automation v2 (spec section 7) — the ONE read of a workspace's automation switches for the modules that act
 * on them (review, task, portal, notification jobs). Lives in {@code tenant::service}, which those modules may already
 * depend on, so no module rule changes to use it.
 *
 * <p>Contract, same as {@link WorkspaceSettingsService#reviewPolicy}: no access check (callers have done theirs), a
 * workspace with no settings row gets the defaults — EVERY switch off, C1-C3 and T1-T5 alike (owner decision 2026-10-04,
 * V70; spec 17/18 item 5 had C1-C3 on) — and every call reads the database, so a saved switch takes effect from the next
 * event (section 7.1). Callers that loop over many tasks should read once per workspace ({@link #of(Collection)}) rather
 * than once per task. What no switch governs stays unconditional for every workspace: V7 (a new cut in the client group
 * revokes the client link and tells the manager), R1, the status-history rows (SWITCH_OFF skips included), dedupe/CAS.
 *
 * <p>SQL readers that join {@code "WorkspaceSettings"} directly must treat a missing row as these defaults: either an
 * inner {@code JOIN} (no row = off) or {@code LEFT JOIN} + {@code COALESCE(s."markOverdueAndRemind", false)} when the
 * query also needs the switched-off workspaces (the deadline sweep writes their SWITCH_OFF rows).
 */
public interface AutomationSwitches {

    /** Every switch of one workspace, defaults when it has no row. */
    Switches of(String workspaceId);

    /** One read for many workspaces; every requested id is in the result, defaults for those without a row. */
    Map<String, Switches> of(Collection<String> workspaceIds);

    /** C1 — move to review when a cut is ready (V1, E1, E1b). */
    default boolean c1(String workspaceId) {
        return of(workspaceId).c1();
    }

    /** C2 — move the task when the client requests changes (V5). */
    default boolean c2(String workspaceId) {
        return of(workspaceId).c2();
    }

    /** C3 — mark overdue and remind before the deadline (D1, D2, 24h/1h). */
    default boolean c3(String workspaceId) {
        return of(workspaceId).c3();
    }

    /** T1 — advance the parent once every output is approved. */
    default boolean t1(String workspaceId) {
        return of(workspaceId).t1();
    }

    /** T2 as it acts: on AND C2 on. The stored value alone is not enough — T2 is inactive while C2 is off. */
    default boolean t2Effective(String workspaceId) {
        return of(workspaceId).t2Effective();
    }

    /** Only client comments written after this count for T2; null when T2 is not in effect. */
    default LocalDateTime t2Since(String workspaceId) {
        return of(workspaceId).t2Since();
    }

    /** T3 — submit revised versions automatically. */
    default boolean t3(String workspaceId) {
        return of(workspaceId).t3();
    }

    /** T4 — editors can't drag or use the status menu (guided buttons and automations still run). */
    default boolean t4(String workspaceId) {
        return of(workspaceId).t4();
    }

    /** V102 Start gate — the assigned editor sees a task's content only after Start (task.util.StartGate reads it). */
    default boolean requireStartToView(String workspaceId) {
        return of(workspaceId).requireStartToView();
    }

    /** T5 — idle reminders, with each sub-item's day count. */
    default IdleReminders t5(String workspaceId) {
        return of(workspaceId).t5();
    }

    /**
     * A workspace's switches at the time of reading.
     *
     * @param reopenAfterClientFeedback      T2 as stored (may be on while C2 is off; then it does nothing)
     * @param reopenAfterClientFeedbackSince when T2 started counting client comments; null while T2 is off
     */
    record Switches(String workspaceId,
                    boolean moveToReviewWhenReady,
                    boolean moveOnClientChanges,
                    boolean markOverdueAndRemind,
                    boolean advanceParentOnOutputsApproved,
                    boolean reopenAfterClientFeedback,
                    LocalDateTime reopenAfterClientFeedbackSince,
                    boolean autoSubmitRevisedVersions,
                    boolean lockStatusForEditors,
                    IdleReminders idleReminders,
                    boolean requireStartToView) {

        /** The shape before V102 (Start gate off) — kept for callers and tests that build switches by hand. */
        public Switches(String workspaceId, boolean moveToReviewWhenReady, boolean moveOnClientChanges,
                        boolean markOverdueAndRemind, boolean advanceParentOnOutputsApproved,
                        boolean reopenAfterClientFeedback, LocalDateTime reopenAfterClientFeedbackSince,
                        boolean autoSubmitRevisedVersions, boolean lockStatusForEditors, IdleReminders idleReminders) {
            this(workspaceId, moveToReviewWhenReady, moveOnClientChanges, markOverdueAndRemind,
                    advanceParentOnOutputsApproved, reopenAfterClientFeedback, reopenAfterClientFeedbackSince,
                    autoSubmitRevisedVersions, lockStatusForEditors, idleReminders, false);
        }

        public static Switches from(WorkspaceSettings s) {
            return new Switches(s.getWorkspaceId(),
                    s.isMoveToReviewWhenReady(), s.isMoveOnClientChanges(), s.isMarkOverdueAndRemind(),
                    s.isAdvanceParentOnOutputsApproved(), s.isReopenAfterClientFeedback(),
                    s.getReopenAfterClientFeedbackSince(), s.isAutoSubmitRevisedVersions(), s.isLockStatusForEditors(),
                    new IdleReminders(s.isRemindWhenIdle(),
                            new IdleRule(s.isIdleManagerReviewEnabled(), s.getIdleManagerReviewDays()),
                            new IdleRule(s.isIdleEditorFixEnabled(), s.getIdleEditorFixDays()),
                            new IdleRule(s.isIdleClientEnabled(), s.getIdleClientDays())),
                    s.isRequireStartToView());
        }

        /**
         * What a workspace that never saved its settings runs on: every switch off (V70), the T5 sub-items at 1 / 1 / 3
         * days behind the off master switch. Also handy for stubbing this interface in tests.
         */
        public static Switches defaults(String workspaceId) {
            return from(WorkspaceSettings.defaults(workspaceId));
        }

        public boolean c1() {
            return moveToReviewWhenReady;
        }

        public boolean c2() {
            return moveOnClientChanges;
        }

        public boolean c3() {
            return markOverdueAndRemind;
        }

        public boolean t1() {
            return advanceParentOnOutputsApproved;
        }

        public boolean t2Effective() {
            return reopenAfterClientFeedback && moveOnClientChanges;
        }

        public LocalDateTime t2Since() {
            return t2Effective() ? reopenAfterClientFeedbackSince : null;
        }

        public boolean t3() {
            return autoSubmitRevisedVersions;
        }

        public boolean t4() {
            return lockStatusForEditors;
        }

        public IdleReminders t5() {
            return idleReminders;
        }
    }

    /**
     * T5. A sub-item reminds only while the master switch is on too; use the {@code ...Days()} accessors, which already
     * apply both, rather than reading the sub-items' raw flags.
     */
    record IdleReminders(boolean enabled, IdleRule managerReview, IdleRule editorFix, IdleRule client) {

        /** Waiting for manager review (A2, A4, A7): days before the manager is reminded, empty when not reminding. */
        public OptionalInt managerReviewDays() {
            return daysIfOn(managerReview);
        }

        /** Waiting for the editor's fix (A3, A6): days before the editor is reminded, empty when not reminding. */
        public OptionalInt editorFixDays() {
            return daysIfOn(editorFix);
        }

        /** Waiting for the client (A5): days before the manager is reminded, empty when not reminding. */
        public OptionalInt clientDays() {
            return daysIfOn(client);
        }

        private OptionalInt daysIfOn(IdleRule rule) {
            return enabled && rule.enabled() ? OptionalInt.of(rule.days()) : OptionalInt.empty();
        }
    }

    /** One T5 sub-item: its own switch and the whole days (1..30) to wait. */
    record IdleRule(boolean enabled, int days) {
    }
}
