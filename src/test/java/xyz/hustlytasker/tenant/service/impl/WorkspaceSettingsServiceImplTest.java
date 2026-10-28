package xyz.hustlytasker.tenant.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.dto.request.UpdateWorkspaceSettingsRequest;
import xyz.hustlytasker.tenant.dto.response.WorkspaceSettingsResponse;
import xyz.hustlytasker.tenant.entity.ClientDownloadPolicy;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Status automation v2 — the "Media & workflow" settings: partial update, the 1..30 day rule, one admin-log row per
 * changed setting (AC47), T2's "since" stamp (section 7.1, no retroactive effect) and T2-while-C2-off (AC34).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WorkspaceSettingsServiceImplTest {

    private static final String WS = "ws1";
    private static final String PROFILE = "p1";
    private static final String ADMIN = "u_admin";
    private static final Instant NOW = Instant.parse("2026-10-03T08:00:00Z");

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceSettingsRepository settingsRepository;
    @Mock private ProfileQuotaPort profileQuotaPort;
    @Mock private AuditPort auditPort;

    private WorkspaceSettingsServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new WorkspaceSettingsServiceImpl(workspaceAccessService, workspaceRepository, settingsRepository,
                profileQuotaPort, auditPort, Clock.fixed(NOW, ZoneOffset.UTC));
        when(workspaceRepository.findById(WS)).thenReturn(Optional.of(Workspace.builder()
                .id(WS).name("Tháng 10/2026").profileId(PROFILE).status(WorkspaceStatus.ACTIVE).build()));
        when(settingsRepository.saveAndFlush(any(WorkspaceSettings.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private void stored(WorkspaceSettings settings) {
        when(settingsRepository.findById(WS)).thenReturn(Optional.of(settings));
        when(settingsRepository.findForUpdate(WS)).thenReturn(Optional.of(settings));
    }

    private static LocalDateTime now() {
        return LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    }

    // Owner decision 2026-10-04 (V70): every automation switch reads OFF for a workspace that never saved its settings.
    @Test
    void aWorkspaceWithNoRowReadsTheDefaults() {
        when(settingsRepository.findById(WS)).thenReturn(Optional.empty());

        WorkspaceSettingsResponse r = service.get("u_member", WS);

        verify(workspaceAccessService).verifyAccess("u_member", WS, WorkspaceRole.MEMBER);
        assertFalse(r.moveToReviewWhenReady());
        assertFalse(r.moveOnClientChanges());
        assertFalse(r.markOverdueAndRemind());
        assertFalse(r.advanceParentOnOutputsApproved());
        assertFalse(r.reopenAfterClientFeedback());
        assertFalse(r.reopenAfterClientFeedbackEffective());
        assertFalse(r.autoSubmitRevisedVersions());
        assertFalse(r.lockStatusForEditors());
        assertFalse(r.remindWhenIdle());
        assertTrue(r.idleManagerReviewEnabled());
        assertEquals(1, r.idleManagerReviewDays());
        assertTrue(r.idleEditorFixEnabled());
        assertEquals(1, r.idleEditorFixDays());
        assertTrue(r.idleClientEnabled());
        assertEquals(3, r.idleClientDays());
        assertFalse(r.extendedEditorPermissions());
        assertTrue(r.supervisorReviewEveryRound());
        assertEquals(ClientDownloadPolicy.AFTER_APPROVAL, r.clientDownloadPolicy());
        assertFalse(r.monthlyRankCountsAdjustments(), "V87: the Monthly rank does not count adjustments by default");
        assertNull(r.updatedAt());
    }

    // Payroll round E2 (owner answer 2026-10-14) — "Count adjustments in the Monthly rank": off by default, read by the
    // payroll module without an access check, saved by an admin like every other setting and audited by its name.
    @Test
    @SuppressWarnings("unchecked")
    void monthlyRankCountsAdjustments_isOffByDefault_isReadForPayroll_andASaveIsAuditedByName() {
        when(settingsRepository.findById(WS)).thenReturn(Optional.empty());
        assertFalse(service.monthlyRankCountsAdjustments(WS), "no settings row: off");
        verifyNoInteractions(workspaceAccessService);

        WorkspaceSettings current = WorkspaceSettings.builder().workspaceId(WS).build();
        stored(current);
        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .monthlyRankCountsAdjustments(true).build());

        assertTrue(r.monthlyRankCountsAdjustments());
        assertTrue(current.isMonthlyRankCountsAdjustments());
        assertTrue(service.monthlyRankCountsAdjustments(WS), "the saved row is what payroll reads");
        verify(workspaceAccessService).verifyAccess(ADMIN, WS, WorkspaceRole.ADMIN);
        verify(profileQuotaPort).assertWriteAllowed(PROFILE);
        ArgumentCaptor<Map<String, Object>> before = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Map<String, Object>> after = ArgumentCaptor.forClass(Map.class);
        verify(auditPort).record(eq(WS), eq(PROFILE), eq(ADMIN), eq("workspace.setting_changed"), eq("WorkspaceSettings"),
                eq(WS), before.capture(), after.capture());
        assertEquals(Map.of("setting", "monthlyRankCountsAdjustments", "value", false), before.getValue());
        assertEquals(Map.of("setting", "monthlyRankCountsAdjustments", "value", true), after.getValue());

        // A member cannot change it (the generic 1103 of every setting), and nothing is written.
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess("u_member", WS, WorkspaceRole.ADMIN);
        AppException e = assertThrows(AppException.class, () -> service.update("u_member", WS,
                UpdateWorkspaceSettingsRequest.builder().monthlyRankCountsAdjustments(false).build()));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, e.getErrorCode());
        assertTrue(current.isMonthlyRankCountsAdjustments());
        verify(settingsRepository, times(1)).saveAndFlush(any());
    }

    @Test
    void onlyAnAdminSaves() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess("u_member", WS, WorkspaceRole.ADMIN);

        AppException e = assertThrows(AppException.class, () -> service.update("u_member", WS,
                UpdateWorkspaceSettingsRequest.builder().lockStatusForEditors(true).build()));

        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, e.getErrorCode());
        verify(settingsRepository, never()).saveAndFlush(any());
        verifyNoInteractions(auditPort);
    }

    @Test
    void nullKeepsAndOnlyTheRequestedSettingsChange() {
        stored(WorkspaceSettings.builder().workspaceId(WS).extendedEditorPermissions(true)
                .moveToReviewWhenReady(true).moveOnClientChanges(true).markOverdueAndRemind(true)
                .advanceParentOnOutputsApproved(true).idleClientDays(5).build());

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .moveToReviewWhenReady(false).remindWhenIdle(true).idleEditorFixDays(2).build());

        assertFalse(r.moveToReviewWhenReady());
        assertTrue(r.remindWhenIdle());
        assertEquals(2, r.idleEditorFixDays());
        // Untouched, including the existing team-permission and T1 values.
        assertTrue(r.extendedEditorPermissions());
        assertTrue(r.advanceParentOnOutputsApproved());
        assertEquals(5, r.idleClientDays());
        assertTrue(r.moveOnClientChanges());
        assertTrue(r.markOverdueAndRemind());
        assertEquals(ADMIN, r.updatedById());
    }

    // AC47 — three switches changed in one save: three admin-log rows, each "setting: from -> to", by the saver.
    @Test
    @SuppressWarnings("unchecked")
    void everyChangedSettingGetsItsOwnAuditRowWithFromAndTo() {
        stored(WorkspaceSettings.builder().workspaceId(WS).build());

        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .advanceParentOnOutputsApproved(true)        // T1 false -> true
                .autoSubmitRevisedVersions(true)             // T3 false -> true
                .idleClientDays(7)                           // T5 3 -> 7
                .markOverdueAndRemind(false)                 // already false (the default, V70): not a change
                .clientDownloadPolicy(ClientDownloadPolicy.AFTER_APPROVAL) // already: not a change
                .build());

        ArgumentCaptor<Map<String, Object>> before = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Map<String, Object>> after = ArgumentCaptor.forClass(Map.class);
        verify(auditPort, times(3)).record(eq(WS), eq(PROFILE), eq(ADMIN), eq("workspace.setting_changed"),
                eq("WorkspaceSettings"), eq(WS), before.capture(), after.capture());
        assertEquals(List.of(
                Map.of("switch", "T1", "setting", "advanceParentOnOutputsApproved", "value", false),
                Map.of("switch", "T3", "setting", "autoSubmitRevisedVersions", "value", false),
                Map.of("switch", "T5", "setting", "idleClientDays", "value", 3)), before.getAllValues());
        assertEquals(List.of(
                Map.of("switch", "T1", "setting", "advanceParentOnOutputsApproved", "value", true),
                Map.of("switch", "T3", "setting", "autoSubmitRevisedVersions", "value", true),
                Map.of("switch", "T5", "setting", "idleClientDays", "value", 7)), after.getAllValues());
        // The old single generic row is gone.
        verify(auditPort, never()).record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void settingsWithoutASwitchCodeAreAuditedByNameAndEnumsByTheirName() {
        stored(WorkspaceSettings.builder().workspaceId(WS).build());

        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .clientDownloadPolicy(ClientDownloadPolicy.MANUAL).build());

        ArgumentCaptor<Map<String, Object>> before = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Map<String, Object>> after = ArgumentCaptor.forClass(Map.class);
        verify(auditPort).record(eq(WS), eq(PROFILE), eq(ADMIN), eq("workspace.setting_changed"), eq("WorkspaceSettings"),
                eq(WS), before.capture(), after.capture());
        assertEquals(Map.of("setting", "clientDownloadPolicy", "value", "AFTER_APPROVAL"), before.getValue());
        assertEquals(Map.of("setting", "clientDownloadPolicy", "value", "MANUAL"), after.getValue());
    }

    @Test
    void aSaveThatChangesNothingWritesNothing() {
        WorkspaceSettings current = WorkspaceSettings.builder().workspaceId(WS).lockStatusForEditors(true).build();
        stored(current);

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .lockStatusForEditors(true).moveToReviewWhenReady(false).idleClientDays(3).build());

        assertTrue(r.lockStatusForEditors());
        verify(settingsRepository, never()).saveAndFlush(any());
        verifyNoInteractions(auditPort);
        assertNull(current.getUpdatedById());
    }

    @Test
    void anEmptySaveOnTheDefaultsCreatesNoRow() {
        when(settingsRepository.findById(WS)).thenReturn(Optional.empty());
        when(settingsRepository.findForUpdate(WS)).thenReturn(Optional.empty());

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, new UpdateWorkspaceSettingsRequest());
        // C1 off is the default (V70): saving it is not a change either.
        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().moveToReviewWhenReady(false).build());

        assertNull(r.updatedAt());
        verify(settingsRepository, never()).insertDefaultsIfMissing(any());
        verify(settingsRepository, never()).saveAndFlush(any());
        verifyNoInteractions(auditPort);
    }

    // Two admins saving at once: the save reads its row locked, so it diffs (and audits) against what is committed.
    @Test
    void aSaveDiffsAgainstTheLockedRowNotAnUnlockedRead() {
        when(settingsRepository.findById(WS)).thenReturn(Optional.of(WorkspaceSettings.builder().workspaceId(WS)
                .moveToReviewWhenReady(true).build()));
        when(settingsRepository.findForUpdate(WS)).thenReturn(Optional.of(WorkspaceSettings.builder().workspaceId(WS)
                .moveToReviewWhenReady(false).build()));

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .moveToReviewWhenReady(false).lockStatusForEditors(true).build());

        assertFalse(r.moveToReviewWhenReady());
        assertTrue(r.lockStatusForEditors());
        // Only T4 changed: C1 was already off in the committed row, so no stale "C1 on -> off" audit row.
        verify(auditPort, times(1)).record(eq(WS), eq(PROFILE), eq(ADMIN), anyString(), anyString(), eq(WS), any(), any());
        verify(settingsRepository, never()).findById(any());
    }

    // A workspace's first save: the defaults row is created (absorbing a concurrent first save), then locked and diffed.
    @Test
    void aFirstSaveCreatesTheDefaultsRowThenLocksIt() {
        WorkspaceSettings inserted = WorkspaceSettings.builder().workspaceId(WS).lockStatusForEditors(true).build();
        when(settingsRepository.findForUpdate(WS)).thenReturn(Optional.empty(), Optional.of(inserted));

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .lockStatusForEditors(true).markOverdueAndRemind(true).build());

        verify(settingsRepository).insertDefaultsIfMissing(WS);
        assertTrue(r.lockStatusForEditors());
        assertTrue(r.markOverdueAndRemind());
        ArgumentCaptor<WorkspaceSettings> saved = ArgumentCaptor.forClass(WorkspaceSettings.class);
        verify(settingsRepository).saveAndFlush(saved.capture());
        assertSame(inserted, saved.getValue());
        // T4 was already on in the row another admin's first save had just committed: only C3 is a change.
        verify(auditPort, times(1)).record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
                any(), any());
    }

    @Test
    void aFailingAuditWriteDoesNotUndoTheSave() {
        stored(WorkspaceSettings.builder().workspaceId(WS).build());
        doThrow(new RuntimeException("audit down")).when(auditPort)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any());

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .lockStatusForEditors(true).markOverdueAndRemind(true).build());

        assertTrue(r.lockStatusForEditors());
        assertTrue(r.markOverdueAndRemind());
        verify(settingsRepository).saveAndFlush(any());
        // Each row is tried on its own: the first failure doesn't skip the second.
        verify(auditPort, times(2)).record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
                any(), any());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 31, 365})
    void idleDayCountsOutside1To30AreRejectedBeforeAnythingChanges(int days) {
        WorkspaceSettings current = WorkspaceSettings.builder().workspaceId(WS).build();
        stored(current);

        for (UpdateWorkspaceSettingsRequest request : List.of(
                UpdateWorkspaceSettingsRequest.builder().remindWhenIdle(true).idleManagerReviewDays(days).build(),
                UpdateWorkspaceSettingsRequest.builder().remindWhenIdle(true).idleEditorFixDays(days).build(),
                UpdateWorkspaceSettingsRequest.builder().remindWhenIdle(true).idleClientDays(days).build())) {
            AppException e = assertThrows(AppException.class, () -> service.update(ADMIN, WS, request));
            assertEquals(ErrorCode.WORKSPACE_SETTINGS_IDLE_DAYS_INVALID, e.getErrorCode());
        }
        assertFalse(current.isRemindWhenIdle());
        verify(settingsRepository, never()).saveAndFlush(any());
        verifyNoInteractions(auditPort);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 30})
    void idleDayCountsAtTheBoundsAreAccepted(int days) {
        stored(WorkspaceSettings.builder().workspaceId(WS).build());

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .idleManagerReviewDays(days).idleEditorFixDays(days).idleClientDays(days).build());

        assertEquals(days, r.idleManagerReviewDays());
        assertEquals(days, r.idleEditorFixDays());
        assertEquals(days, r.idleClientDays());
    }

    // AC34 — T2 may be stored on while C2 is off; it is then inactive, which the response says.
    @Test
    void t2CanBeSwitchedOnWhileC2IsOffButIsNotInEffect() {
        stored(WorkspaceSettings.builder().workspaceId(WS).moveOnClientChanges(false).build());

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .reopenAfterClientFeedback(true).build());

        assertTrue(r.reopenAfterClientFeedback());
        assertFalse(r.moveOnClientChanges());
        assertFalse(r.reopenAfterClientFeedbackEffective());
        assertEquals(now(), r.reopenAfterClientFeedbackSince());
    }

    @Test
    void switchingT2OnStampsNowAndOffClearsIt() {
        WorkspaceSettings current = WorkspaceSettings.builder().workspaceId(WS).moveOnClientChanges(true).build();
        stored(current);

        WorkspaceSettingsResponse on = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .reopenAfterClientFeedback(true).build());
        assertTrue(on.reopenAfterClientFeedbackEffective());
        assertEquals(now(), on.reopenAfterClientFeedbackSince());

        WorkspaceSettingsResponse off = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .reopenAfterClientFeedback(false).build());
        assertFalse(off.reopenAfterClientFeedback());
        assertNull(off.reopenAfterClientFeedbackSince());
    }

    @Test
    void t2KeepsItsStartWhileItStaysInEffect() {
        LocalDateTime since = now().minusDays(10);
        stored(WorkspaceSettings.builder().workspaceId(WS).moveOnClientChanges(true).reopenAfterClientFeedback(true)
                .reopenAfterClientFeedbackSince(since).build());

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .reopenAfterClientFeedback(true).autoSubmitRevisedVersions(true).build());

        assertEquals(since, r.reopenAfterClientFeedbackSince());
    }

    // C2 back on under a T2 that stayed on: comments written while T2 did nothing must not reopen anything.
    @Test
    void t2RestartsWhenC2ComesBackOn() {
        stored(WorkspaceSettings.builder().workspaceId(WS).reopenAfterClientFeedback(true).moveOnClientChanges(false)
                .reopenAfterClientFeedbackSince(now().minusDays(10)).build());

        WorkspaceSettingsResponse r = service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder()
                .moveOnClientChanges(true).build());

        assertTrue(r.reopenAfterClientFeedbackEffective());
        assertEquals(now(), r.reopenAfterClientFeedbackSince());
    }

    // ---- V75 "on since" stamps: T5 (owner decision 2026-10-08) and C3 (spec 7.1, no retroactive effect).

    /** T5's frame: the JVM's local time, like Task.statusChangedAt (TaskIdleReminderScheduler.now). */
    private static LocalDateTime nowInJvmZone() {
        return LocalDateTime.ofInstant(NOW, ZoneId.systemDefault());
    }

    /** C3's frame: the deadlines' — UTC since V103 (Vietnam wall time before). NOW = 08:00 UTC = 15:00 in Vietnam. */
    private static LocalDateTime nowInVietnam() {
        return LocalDateTime.of(2026, 10, 3, 8, 0);
    }

    @Test
    void switchingT5OnStampsNow_keepsItWhileOn_offClearsIt_andOnAgainStampsAnew() {
        WorkspaceSettings current = WorkspaceSettings.builder().workspaceId(WS).build();
        stored(current);

        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().remindWhenIdle(true).build());
        assertEquals(nowInJvmZone(), current.getRemindWhenIdleSince());

        LocalDateTime earlier = nowInJvmZone().minusDays(4);
        current.setRemindWhenIdleSince(earlier);
        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().remindWhenIdle(true).idleClientDays(5).build());
        assertEquals(earlier, current.getRemindWhenIdleSince(), "a save that keeps T5 on keeps its start");

        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().remindWhenIdle(false).build());
        assertNull(current.getRemindWhenIdleSince());

        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().remindWhenIdle(true).build());
        assertEquals(nowInJvmZone(), current.getRemindWhenIdleSince(), "switched on again: counted from now");
    }

    @Test
    void switchingC3OnStampsNowInTheDeadlinesFrame_keepsItWhileOn_andOffClearsIt() {
        WorkspaceSettings current = WorkspaceSettings.builder().workspaceId(WS).build();
        stored(current);

        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().markOverdueAndRemind(true).build());
        assertEquals(nowInVietnam(), current.getMarkOverdueAndRemindSince(), "the deadlines' frame, not the server's");

        LocalDateTime earlier = nowInVietnam().minusDays(2);
        current.setMarkOverdueAndRemindSince(earlier);
        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().moveToReviewWhenReady(true).build());
        assertEquals(earlier, current.getMarkOverdueAndRemindSince(), "another switch saved: C3 keeps its start");

        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().markOverdueAndRemind(false).build());
        assertNull(current.getMarkOverdueAndRemindSince());
    }

    @Test
    void savingRequiresAnActiveWorkspaceAndTheWriteLock() {
        when(workspaceRepository.findById(WS)).thenReturn(Optional.of(Workspace.builder()
                .id(WS).profileId(PROFILE).status(WorkspaceStatus.SOFT_DELETED).build()));

        AppException e = assertThrows(AppException.class, () -> service.update(ADMIN, WS,
                UpdateWorkspaceSettingsRequest.builder().lockStatusForEditors(true).build()));

        assertEquals(ErrorCode.WORKSPACE_NOT_ACTIVE, e.getErrorCode());
        verify(profileQuotaPort, never()).assertWriteAllowed(anyString());
        verify(settingsRepository, never()).saveAndFlush(any());
    }

    @Test
    void theSavedRowIsTheOneReturned() {
        WorkspaceSettings current = WorkspaceSettings.builder().workspaceId(WS).build();
        stored(current);
        ArgumentCaptor<WorkspaceSettings> saved = ArgumentCaptor.forClass(WorkspaceSettings.class);

        service.update(ADMIN, WS, UpdateWorkspaceSettingsRequest.builder().lockStatusForEditors(true).build());

        verify(settingsRepository).saveAndFlush(saved.capture());
        assertSame(current, saved.getValue());
        assertTrue(saved.getValue().isLockStatusForEditors());
        verify(profileQuotaPort).assertWriteAllowed(PROFILE);
    }
}
