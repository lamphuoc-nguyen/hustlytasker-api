package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.constant.AppConstants;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.audit.AuditPort;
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
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceSettingsServiceImpl implements WorkspaceSettingsService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** Spec 7.1: one admin-log row per changed setting, "from -> to". The agency audit-log page reads these rows. */
    static final String AUDIT_ACTION = "workspace.setting_changed";
    static final String AUDIT_TARGET_TYPE = "WorkspaceSettings";

    /**
     * The frame deadlines are stored in (Vietnam wall time, TaskDeadlines.ZONE — tenant cannot see the task module): C3's
     * "on since" stamp is compared with deadlines.
     */
    static final ZoneId DEADLINE_ZONE = ZoneId.of(AppConstants.TIME_ZONE_DEFAULT);

    static final int MIN_IDLE_DAYS = 1;
    static final int MAX_IDLE_DAYS = 30;

    /**
     * Every setting an admin can change: its switch code on the spec's screen (null for the team-permission and download
     * settings, which have none), its field name, and how to read, write and request it. Diffing and the audit go
     * through this one list, so a new column added here is audited without anyone remembering to.
     */
    private record Setting<T>(String code, String key,
                              Function<WorkspaceSettings, T> current,
                              BiConsumer<WorkspaceSettings, T> write,
                              Function<UpdateWorkspaceSettingsRequest, T> requested) {
    }

    private static final List<Setting<?>> SETTINGS = List.of(
            new Setting<Boolean>(null, "extendedEditorPermissions", WorkspaceSettings::isExtendedEditorPermissions,
                    WorkspaceSettings::setExtendedEditorPermissions, UpdateWorkspaceSettingsRequest::getExtendedEditorPermissions),
            new Setting<Boolean>(null, "supervisorReviewEveryRound", WorkspaceSettings::isSupervisorReviewEveryRound,
                    WorkspaceSettings::setSupervisorReviewEveryRound, UpdateWorkspaceSettingsRequest::getSupervisorReviewEveryRound),
            new Setting<ClientDownloadPolicy>(null, "clientDownloadPolicy", WorkspaceSettings::getClientDownloadPolicy,
                    WorkspaceSettings::setClientDownloadPolicy, UpdateWorkspaceSettingsRequest::getClientDownloadPolicy),
            new Setting<Boolean>("C1", "moveToReviewWhenReady", WorkspaceSettings::isMoveToReviewWhenReady,
                    WorkspaceSettings::setMoveToReviewWhenReady, UpdateWorkspaceSettingsRequest::getMoveToReviewWhenReady),
            new Setting<Boolean>("C2", "moveOnClientChanges", WorkspaceSettings::isMoveOnClientChanges,
                    WorkspaceSettings::setMoveOnClientChanges, UpdateWorkspaceSettingsRequest::getMoveOnClientChanges),
            new Setting<Boolean>("C3", "markOverdueAndRemind", WorkspaceSettings::isMarkOverdueAndRemind,
                    WorkspaceSettings::setMarkOverdueAndRemind, UpdateWorkspaceSettingsRequest::getMarkOverdueAndRemind),
            new Setting<Boolean>("T1", "advanceParentOnOutputsApproved", WorkspaceSettings::isAdvanceParentOnOutputsApproved,
                    WorkspaceSettings::setAdvanceParentOnOutputsApproved, UpdateWorkspaceSettingsRequest::getAdvanceParentOnOutputsApproved),
            new Setting<Boolean>("T2", "reopenAfterClientFeedback", WorkspaceSettings::isReopenAfterClientFeedback,
                    WorkspaceSettings::setReopenAfterClientFeedback, UpdateWorkspaceSettingsRequest::getReopenAfterClientFeedback),
            new Setting<Boolean>("T3", "autoSubmitRevisedVersions", WorkspaceSettings::isAutoSubmitRevisedVersions,
                    WorkspaceSettings::setAutoSubmitRevisedVersions, UpdateWorkspaceSettingsRequest::getAutoSubmitRevisedVersions),
            new Setting<Boolean>("T4", "lockStatusForEditors", WorkspaceSettings::isLockStatusForEditors,
                    WorkspaceSettings::setLockStatusForEditors, UpdateWorkspaceSettingsRequest::getLockStatusForEditors),
            // V102 (Start gate, 2026-10-28) — Team permissions, next to T4; no switch code (not a status automation).
            new Setting<Boolean>(null, "requireStartToView", WorkspaceSettings::isRequireStartToView,
                    WorkspaceSettings::setRequireStartToView, UpdateWorkspaceSettingsRequest::getRequireStartToView),
            new Setting<Boolean>("T5", "remindWhenIdle", WorkspaceSettings::isRemindWhenIdle,
                    WorkspaceSettings::setRemindWhenIdle, UpdateWorkspaceSettingsRequest::getRemindWhenIdle),
            new Setting<Boolean>("T5", "idleManagerReviewEnabled", WorkspaceSettings::isIdleManagerReviewEnabled,
                    WorkspaceSettings::setIdleManagerReviewEnabled, UpdateWorkspaceSettingsRequest::getIdleManagerReviewEnabled),
            new Setting<Integer>("T5", "idleManagerReviewDays", WorkspaceSettings::getIdleManagerReviewDays,
                    WorkspaceSettings::setIdleManagerReviewDays, UpdateWorkspaceSettingsRequest::getIdleManagerReviewDays),
            new Setting<Boolean>("T5", "idleEditorFixEnabled", WorkspaceSettings::isIdleEditorFixEnabled,
                    WorkspaceSettings::setIdleEditorFixEnabled, UpdateWorkspaceSettingsRequest::getIdleEditorFixEnabled),
            new Setting<Integer>("T5", "idleEditorFixDays", WorkspaceSettings::getIdleEditorFixDays,
                    WorkspaceSettings::setIdleEditorFixDays, UpdateWorkspaceSettingsRequest::getIdleEditorFixDays),
            new Setting<Boolean>("T5", "idleClientEnabled", WorkspaceSettings::isIdleClientEnabled,
                    WorkspaceSettings::setIdleClientEnabled, UpdateWorkspaceSettingsRequest::getIdleClientEnabled),
            new Setting<Integer>("T5", "idleClientDays", WorkspaceSettings::getIdleClientDays,
                    WorkspaceSettings::setIdleClientDays, UpdateWorkspaceSettingsRequest::getIdleClientDays),
            // V87 (payroll round E2, owner answer 2026-10-14) — General › Payroll: the Monthly rank counts adjustments.
            new Setting<Boolean>(null, "monthlyRankCountsAdjustments", WorkspaceSettings::isMonthlyRankCountsAdjustments,
                    WorkspaceSettings::setMonthlyRankCountsAdjustments,
                    UpdateWorkspaceSettingsRequest::getMonthlyRankCountsAdjustments)
    );

    /** One changed setting of a save. */
    private record Change(String code, String key, Object from, Object to) {
    }

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceSettingsRepository settingsRepository;
    private final ProfileQuotaPort profileQuotaPort;
    private final AuditPort tenantAuditPort;
    /** Stamps when T2 / T5 / C3 start counting; injectable so the boundary is testable (F05 A9). */
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public WorkspaceSettingsResponse get(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        return WorkspaceSettingsResponse.from(load(workspaceId));
    }

    @Override
    @Transactional
    public WorkspaceSettingsResponse update(String callerUserId, String workspaceId, UpdateWorkspaceSettingsRequest request) {
        // Same order as renameWorkspace: access (generic) → ACTIVE → plan write lock.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        profileQuotaPort.assertWriteAllowed(workspace.getProfileId());
        // Checked before anything is applied: one bad day count rejects the whole save, as the screen saves at once.
        checkIdleDays(request.getIdleManagerReviewDays());
        checkIdleDays(request.getIdleEditorFixDays());
        checkIdleDays(request.getIdleClientDays());

        // Locked read: the diff, the T2 stamp and each audit row's "from" are computed from the committed row, and a
        // concurrent save waits for this one instead of overwriting it with the whole row it read before.
        WorkspaceSettings settings = settingsRepository.findForUpdate(workspaceId).orElse(null);
        if (settings == null) {
            if (diff(WorkspaceSettings.defaults(workspaceId), request).isEmpty()) {
                // Nothing to save and nothing to log — also no row is created for a workspace still on the defaults.
                return WorkspaceSettingsResponse.from(WorkspaceSettings.defaults(workspaceId));
            }
            // First save: create the defaults row (or find the one a concurrent first save just created), then lock it.
            settingsRepository.insertDefaultsIfMissing(workspaceId);
            settings = settingsRepository.findForUpdate(workspaceId)
                    .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        }
        boolean t2WasOn = settings.isReopenAfterClientFeedback();
        boolean t2WasEffective = t2WasOn && settings.isMoveOnClientChanges();
        boolean t5WasOn = settings.isRemindWhenIdle();
        boolean c3WasOn = settings.isMarkOverdueAndRemind();

        List<Change> changes = diff(settings, request);
        if (changes.isEmpty()) {
            return WorkspaceSettingsResponse.from(settings);
        }
        stampReopenAfterClientFeedbackSince(settings, t2WasOn, t2WasEffective);
        stampRemindWhenIdleSince(settings, t5WasOn);
        stampMarkOverdueAndRemindSince(settings, c3WasOn);
        settings.setUpdatedById(callerUserId);
        WorkspaceSettings saved = settingsRepository.saveAndFlush(settings);

        // Who can send work to a client, and what moves by itself, are permission changes — logged like one.
        AUDIT_LOG.info("event=WORKSPACE_SETTINGS_UPDATED userId={} workspaceId={} changes={}", callerUserId, workspaceId,
                changes.stream().map(c -> c.key() + ":" + c.from() + "->" + c.to()).toList());
        for (Change change : changes) {
            try {
                tenantAuditPort.record(workspaceId, workspace.getProfileId(), callerUserId, AUDIT_ACTION,
                        AUDIT_TARGET_TYPE, workspaceId, auditData(change, change.from()), auditData(change, change.to()));
            } catch (RuntimeException e) {
                // Best-effort (AuditLogService rule (a)): the saved row and its updatedById/updatedAt still tell the story.
                log.warn("tenant.workspace.audit_write_failed action={} workspaceId={} key={}",
                        AUDIT_ACTION, workspaceId, change.key(), e);
            }
        }
        return WorkspaceSettingsResponse.from(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public ClientDownloadPolicy clientDownloadPolicy(String workspaceId) {
        return load(workspaceId).getClientDownloadPolicy();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean monthlyRankCountsAdjustments(String workspaceId) {
        return load(workspaceId).isMonthlyRankCountsAdjustments();
    }

    @Override
    @Transactional(readOnly = true)
    public ReviewPolicy reviewPolicy(String workspaceId) {
        WorkspaceSettings s = load(workspaceId);
        return new ReviewPolicy(s.isExtendedEditorPermissions(), s.isSupervisorReviewEveryRound(),
                s.isAdvanceParentOnOutputsApproved(), s.isReopenAfterClientFeedback(), s.isAutoSubmitRevisedVersions());
    }

    private WorkspaceSettings load(String workspaceId) {
        return settingsRepository.findById(workspaceId).orElseGet(() -> WorkspaceSettings.defaults(workspaceId));
    }

    /** Applies the request to {@code settings} and returns what changed, in screen order. */
    private static List<Change> diff(WorkspaceSettings settings, UpdateWorkspaceSettingsRequest request) {
        List<Change> changes = new ArrayList<>();
        for (Setting<?> setting : SETTINGS) {
            applyIfChanged(setting, settings, request, changes);
        }
        return changes;
    }

    private static <T> void applyIfChanged(Setting<T> setting, WorkspaceSettings settings,
                                           UpdateWorkspaceSettingsRequest request, List<Change> changes) {
        T wanted = setting.requested().apply(request);
        if (wanted == null) {
            return; // PATCH: null keeps the current value.
        }
        T current = setting.current().apply(settings);
        if (wanted.equals(current)) {
            return;
        }
        setting.write().accept(settings, wanted);
        changes.add(new Change(setting.code(), setting.key(), current, wanted));
    }

    private static void checkIdleDays(Integer days) {
        if (days != null && (days < MIN_IDLE_DAYS || days > MAX_IDLE_DAYS)) {
            throw new AppException(ErrorCode.WORKSPACE_SETTINGS_IDLE_DAYS_INVALID);
        }
    }

    /**
     * T2 counts only client comments written while it is in effect (spec 7.1: no retroactive effect). It restarts when
     * T2 is switched on, and also when C2 comes back on under a T2 that stayed on — comments made while C2 was off were
     * written while T2 did nothing, and turning C2 off cancelled any pending reopen (7.2 step 5, R12: a cancelled timer
     * must not come back when the switch does). The start is still never before T2 was switched on, as the product
     * decision requires; it only moves later. Off clears it.
     */
    private void stampReopenAfterClientFeedbackSince(WorkspaceSettings settings, boolean t2WasOn, boolean t2WasEffective) {
        if (!settings.isReopenAfterClientFeedback()) {
            settings.setReopenAfterClientFeedbackSince(null);
            return;
        }
        boolean t2Effective = settings.isMoveOnClientChanges();
        if (!t2WasOn || (!t2WasEffective && t2Effective)) {
            settings.setReopenAfterClientFeedbackSince(LocalDateTime.now(clock));
        }
    }

    /**
     * T5 (owner decision 2026-10-08, V75): switching T5 on never reminds about waits that started before — the reminder job
     * counts each wait from the later of the status entry and this stamp. Stamped when T5 goes off -> on (again on every
     * switch-on), kept while it stays on, cleared when it goes off. In the frame of {@code Task.statusChangedAt}: the
     * JVM's local time (TaskIdleReminderScheduler.now).
     */
    private void stampRemindWhenIdleSince(WorkspaceSettings settings, boolean t5WasOn) {
        if (!settings.isRemindWhenIdle()) {
            settings.setRemindWhenIdleSince(null);
        } else if (!t5WasOn) {
            settings.setRemindWhenIdleSince(LocalDateTime.now(clock.withZone(ZoneId.systemDefault())));
        }
    }

    /**
     * C3 (spec 7.1, no retroactive effect, V75): a deadline that fell due before C3 was switched on passed while it was
     * off — the sweep records the skip and never flips nor announces it, even before its hourly off-pass ran. Stamped
     * when C3 goes off -> on, kept while it stays on, cleared when it goes off. In the deadlines' frame (Vietnam wall time).
     */
    private void stampMarkOverdueAndRemindSince(WorkspaceSettings settings, boolean c3WasOn) {
        if (!settings.isMarkOverdueAndRemind()) {
            settings.setMarkOverdueAndRemindSince(null);
        } else if (!c3WasOn) {
            settings.setMarkOverdueAndRemindSince(LocalDateTime.now(clock.withZone(DEADLINE_ZONE)));
        }
    }

    private static Map<String, Object> auditData(Change change, Object value) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (change.code() != null) {
            data.put("switch", change.code());
        }
        data.put("setting", change.key());
        data.put("value", value instanceof Enum<?> e ? e.name() : value);
        return data;
    }
}
