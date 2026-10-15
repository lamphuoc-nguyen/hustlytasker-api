package xyz.hustlytasker.tenant.entity;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The defaults: every automation switch off (owner decision 2026-10-04, V70 — overrides section 18 item 5, which had C1-C3
 * on); the T5 sub-items stay enabled at 1 / 1 / 3 days behind the off master switch. (The rollover copy tests went with
 * Roll over — payroll period round A.)
 */
class WorkspaceSettingsTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 1, 0, 5);

    @Test
    void defaultsAreEverySwitchOff() {
        WorkspaceSettings s = WorkspaceSettings.defaults("ws");

        assertEquals(false, s.isMoveToReviewWhenReady());
        assertEquals(false, s.isMoveOnClientChanges());
        assertEquals(false, s.isMarkOverdueAndRemind());
        assertEquals(false, s.isAdvanceParentOnOutputsApproved());
        assertEquals(false, s.isReopenAfterClientFeedback());
        assertEquals(false, s.isAutoSubmitRevisedVersions());
        assertEquals(false, s.isLockStatusForEditors());
        assertEquals(false, s.isRemindWhenIdle());
        assertEquals(true, s.isIdleManagerReviewEnabled());
        assertEquals(1, s.getIdleManagerReviewDays());
        assertEquals(true, s.isIdleEditorFixEnabled());
        assertEquals(1, s.getIdleEditorFixDays());
        assertEquals(true, s.isIdleClientEnabled());
        assertEquals(3, s.getIdleClientDays());
        assertNull(s.getReopenAfterClientFeedbackSince());
        // V87 (payroll round E2, owner answer 2026-10-14): the Monthly rank does not count adjustments until switched on.
        assertEquals(false, s.isMonthlyRankCountsAdjustments());
    }

    @Test
    void everyWriteKeepsT2AndItsStartTogether() {
        WorkspaceSettings on = WorkspaceSettings.builder().workspaceId("ws").reopenAfterClientFeedback(true).build();
        on.touch();
        assertNotNull(on.getReopenAfterClientFeedbackSince());

        LocalDateTime kept = NOW.minusDays(3);
        on.setReopenAfterClientFeedbackSince(kept);
        on.touch();
        assertEquals(kept, on.getReopenAfterClientFeedbackSince());

        on.setReopenAfterClientFeedback(false);
        on.touch();
        assertNull(on.getReopenAfterClientFeedbackSince());
    }

    /** V75: T5 on => a start the reminder job counts from, off => none; C3 off => none (C3's start is the service's). */
    @Test
    void everyWriteKeepsT5AndItsStartTogether_andC3OffClearsItsStart() {
        WorkspaceSettings s = WorkspaceSettings.builder().workspaceId("ws").remindWhenIdle(true).markOverdueAndRemind(true)
                .build();
        s.touch();
        assertNotNull(s.getRemindWhenIdleSince());
        assertNull(s.getMarkOverdueAndRemindSince(), "C3 on without a start reads as on since always");

        LocalDateTime kept = NOW.minusDays(3);
        s.setRemindWhenIdleSince(kept);
        s.setMarkOverdueAndRemindSince(kept);
        s.touch();
        assertEquals(kept, s.getRemindWhenIdleSince());
        assertEquals(kept, s.getMarkOverdueAndRemindSince());

        s.setRemindWhenIdle(false);
        s.setMarkOverdueAndRemind(false);
        s.touch();
        assertNull(s.getRemindWhenIdleSince());
        assertNull(s.getMarkOverdueAndRemindSince());
    }
}
