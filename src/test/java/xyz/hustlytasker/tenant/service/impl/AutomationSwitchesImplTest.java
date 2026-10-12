package xyz.hustlytasker.tenant.service.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches.IdleReminders;
import xyz.hustlytasker.tenant.service.AutomationSwitches.Switches;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The one read of the automation switches other modules use (spec section 7). */
@ExtendWith(MockitoExtension.class)
class AutomationSwitchesImplTest {

    private static final LocalDateTime SINCE = LocalDateTime.of(2026, 10, 2, 9, 0);

    @Mock private WorkspaceSettingsRepository settingsRepository;

    @InjectMocks private AutomationSwitchesImpl switches;

    // Owner decision 2026-10-04 (V70): a workspace with no settings row runs with EVERY switch off, C1-C3 included.
    @Test
    void aWorkspaceThatNeverSavedRunsWithEverySwitchOff() {
        when(settingsRepository.findById("ws")).thenReturn(Optional.empty());

        Switches s = switches.of("ws");

        assertFalse(s.c1());
        assertFalse(s.c2());
        assertFalse(s.c3());
        assertFalse(s.t1());
        assertFalse(s.t2Effective());
        assertNull(s.t2Since());
        assertFalse(s.t3());
        assertFalse(s.t4());
        assertFalse(s.t5().enabled());
        assertEquals(OptionalInt.empty(), s.t5().managerReviewDays());
        assertEquals(OptionalInt.empty(), s.t5().editorFixDays());
        assertEquals(OptionalInt.empty(), s.t5().clientDays());
        assertEquals(Switches.defaults("ws"), s);
    }

    // The shortcuts other modules call agree with the record: no row = off for every one of them.
    @Test
    void theShortcutsReadEverySwitchOffForAWorkspaceWithoutARow() {
        when(settingsRepository.findById("ws")).thenReturn(Optional.empty());

        assertFalse(switches.c1("ws"));
        assertFalse(switches.c2("ws"));
        assertFalse(switches.c3("ws"));
        assertFalse(switches.t1("ws"));
        assertFalse(switches.t2Effective("ws"));
        assertNull(switches.t2Since("ws"));
        assertFalse(switches.t3("ws"));
        assertFalse(switches.t4("ws"));
        assertFalse(switches.t5("ws").enabled());
    }

    @Test
    void theShortcutsReadTheStoredSwitches() {
        when(settingsRepository.findById("ws")).thenReturn(Optional.of(WorkspaceSettings.builder().workspaceId("ws")
                .moveToReviewWhenReady(false).moveOnClientChanges(true).markOverdueAndRemind(false)
                .advanceParentOnOutputsApproved(true).reopenAfterClientFeedback(true).reopenAfterClientFeedbackSince(SINCE)
                .autoSubmitRevisedVersions(true).lockStatusForEditors(true).build()));

        assertFalse(switches.c1("ws"));
        assertTrue(switches.c2("ws"));
        assertFalse(switches.c3("ws"));
        assertTrue(switches.t1("ws"));
        assertTrue(switches.t2Effective("ws"));
        assertEquals(SINCE, switches.t2Since("ws"));
        assertTrue(switches.t3("ws"));
        assertTrue(switches.t4("ws"));
    }

    // AC34 — T2 stored on but C2 off: T2 does nothing, and has no start for comments to count from.
    @Test
    void t2IsNotInEffectWhileC2IsOff() {
        when(settingsRepository.findById("ws")).thenReturn(Optional.of(WorkspaceSettings.builder().workspaceId("ws")
                .moveOnClientChanges(false).reopenAfterClientFeedback(true).reopenAfterClientFeedbackSince(SINCE).build()));

        Switches s = switches.of("ws");

        assertTrue(s.reopenAfterClientFeedback());
        assertFalse(s.t2Effective());
        assertNull(s.t2Since());
    }

    @Test
    void anIdleSubItemRemindsOnlyWhileT5IsOn() {
        when(settingsRepository.findById("ws")).thenReturn(Optional.of(WorkspaceSettings.builder().workspaceId("ws")
                .remindWhenIdle(true).idleManagerReviewDays(2).idleEditorFixEnabled(false).idleClientDays(5).build()));
        when(settingsRepository.findById("ws_off")).thenReturn(Optional.of(WorkspaceSettings.builder().workspaceId("ws_off")
                .remindWhenIdle(false).idleManagerReviewDays(2).build()));

        IdleReminders on = switches.t5("ws");
        assertEquals(OptionalInt.of(2), on.managerReviewDays());
        assertEquals(OptionalInt.empty(), on.editorFixDays());
        assertEquals(OptionalInt.of(5), on.clientDays());

        IdleReminders off = switches.t5("ws_off");
        assertTrue(off.managerReview().enabled());
        assertEquals(OptionalInt.empty(), off.managerReviewDays());
        assertEquals(OptionalInt.empty(), off.clientDays());
    }

    @Test
    void oneReadForManyWorkspacesFillsDefaultsForThoseWithoutARow() {
        when(settingsRepository.findAllById(List.of("ws_a", "ws_b"))).thenReturn(List.of(
                WorkspaceSettings.builder().workspaceId("ws_b").markOverdueAndRemind(true).build()));

        Map<String, Switches> all = switches.of(List.of("ws_a", "ws_b"));

        assertEquals(List.of("ws_a", "ws_b"), List.copyOf(all.keySet()));
        assertFalse(all.get("ws_a").c3());
        assertEquals(Switches.defaults("ws_a"), all.get("ws_a"));
        assertTrue(all.get("ws_b").c3());
    }

    // A task orphaned by a workspace hard delete has workspaceId = null: the overdue sweep still finds it. It reads the
    // documented defaults instead of throwing out of Spring Data's null-id check.
    @Test
    void aTaskWithoutAWorkspaceRunsOnTheDefaults() {
        Switches s = switches.of((String) null);

        assertEquals(Switches.defaults(null), s);
        assertFalse(switches.c3(null));
        verifyNoInteractions(settingsRepository);
    }

    @Test
    void aBatchWithNullIdsLooksUpOnlyTheRealOnes() {
        when(settingsRepository.findAllById(List.of("ws_a"))).thenReturn(List.of(
                WorkspaceSettings.builder().workspaceId("ws_a").markOverdueAndRemind(true).build()));

        Map<String, Switches> all = switches.of(Arrays.asList("ws_a", null));

        assertTrue(all.get("ws_a").c3());
        assertTrue(all.containsKey(null));
        assertEquals(Switches.defaults(null), all.get(null));
        verify(settingsRepository).findAllById(List.of("ws_a"));

        assertFalse(switches.of(Arrays.asList((String) null)).get(null).c1());
        verify(settingsRepository, times(1)).findAllById(any());
    }
}
