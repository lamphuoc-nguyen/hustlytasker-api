package xyz.hustlytasker.tenant.entity;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.LocalDateTime;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;

/** Spec 7.1 rollover (AC50) and the V66 defaults (section 18 item 5: C1-C3 on, T1-T5 off). */
class WorkspaceSettingsTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 1, 0, 5);

    /** Fields that describe the row rather than a setting; copyFor sets these itself. */
    private static final Set<String> NOT_SETTINGS =
            Set.of("workspaceId", "updatedById", "updatedAt", "reopenAfterClientFeedbackSince");

    @Test
    void defaultsAreCoreOnAndOptionalOff() {
        WorkspaceSettings s = WorkspaceSettings.defaults("ws");

        assertEquals(true, s.isMoveToReviewWhenReady());
        assertEquals(true, s.isMoveOnClientChanges());
        assertEquals(true, s.isMarkOverdueAndRemind());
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
    }

    /**
     * Every setting — including ones added after this test — must reach the next month. Each field is set to something
     * other than its default by reflection, so a column someone forgets in copyFor fails here.
     */
    @Test
    void copyForCarriesEverySettingToTheNextMonth() throws Exception {
        WorkspaceSettings source = WorkspaceSettings.defaults("ws_sep");
        WorkspaceSettings defaults = WorkspaceSettings.defaults("ws_sep");
        for (Field f : settingFields()) {
            f.set(source, notDefault(f, f.get(defaults)));
        }
        source.setReopenAfterClientFeedback(true);
        source.setReopenAfterClientFeedbackSince(NOW.minusDays(20));
        source.setUpdatedById("u_old");

        WorkspaceSettings copy = source.copyFor("ws_oct", "u_admin", NOW);

        for (Field f : settingFields()) {
            assertEquals(f.get(source), f.get(copy), "rollover drops " + f.getName());
            assertNotEquals(f.get(defaults), f.get(copy), "test did not move " + f.getName() + " off its default");
        }
        assertEquals("ws_oct", copy.getWorkspaceId());
        assertEquals("u_admin", copy.getUpdatedById());
        // T2 restarts in the new month: September's comments never reopen an October task.
        assertEquals(NOW, copy.getReopenAfterClientFeedbackSince());
        assertEquals("ws_sep", source.getWorkspaceId());
    }

    @Test
    void copyForLeavesTheT2StartEmptyWhenT2IsOff() {
        WorkspaceSettings source = WorkspaceSettings.builder().workspaceId("ws_sep").advanceParentOnOutputsApproved(true)
                .autoSubmitRevisedVersions(true).build();

        WorkspaceSettings copy = source.copyFor("ws_oct", "u_admin", NOW);

        assertEquals(true, copy.isAdvanceParentOnOutputsApproved());
        assertEquals(true, copy.isAutoSubmitRevisedVersions());
        assertNull(copy.getReopenAfterClientFeedbackSince());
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

    private static Iterable<Field> settingFields() {
        java.util.List<Field> fields = new java.util.ArrayList<>();
        for (Field f : WorkspaceSettings.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || NOT_SETTINGS.contains(f.getName())) {
                continue;
            }
            f.setAccessible(true);
            fields.add(f);
        }
        return fields;
    }

    private static Object notDefault(Field f, Object defaultValue) {
        Class<?> type = f.getType();
        if (type == boolean.class) {
            return !(Boolean) defaultValue;
        }
        if (type == int.class) {
            return (Integer) defaultValue + 7;
        }
        if (type == ClientDownloadPolicy.class) {
            return defaultValue == ClientDownloadPolicy.MANUAL ? ClientDownloadPolicy.ALWAYS : ClientDownloadPolicy.MANUAL;
        }
        if (type == String.class) {
            return "changed";
        }
        fail("Add a non-default value for " + f.getName() + " (" + type.getSimpleName() + ")");
        return null;
    }
}
