package xyz.hustlytasker.tenant;

import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;

import java.util.function.Consumer;

/**
 * Test fixture — a workspace's automation switches, saved through the real repository.
 *
 * <p>Owner decision 2026-10-04 (V70): EVERY switch (C1-C3, T1-T5) defaults OFF, for new and existing workspaces. A test
 * that exercises an automation therefore turns its switch on in its own setup, here; a test that relies on nothing moving
 * by itself needs no row at all. Always-on behaviour (V7 client-link revoke, R1, history rows) needs no switch.
 */
public final class AutomationSwitchesFixture {

    private AutomationSwitchesFixture() {
    }

    /** The workspace's row (or the all-off defaults when it has none), changed by {@code change}, saved and flushed. */
    public static WorkspaceSettings save(WorkspaceSettingsRepository repository, String workspaceId,
                                         Consumer<WorkspaceSettings> change) {
        WorkspaceSettings settings = repository.findById(workspaceId)
                .orElseGet(() -> WorkspaceSettings.defaults(workspaceId));
        change.accept(settings);
        return repository.saveAndFlush(settings);
    }

    /**
     * C1, C2 and C3 on (the rest as stored) — what every workspace ran on before V70. For tests of the ready-cut move (C1),
     * the client's Request changes (C2) and the deadline sweep / overdue flag (C3).
     */
    public static WorkspaceSettings coreOn(WorkspaceSettingsRepository repository, String workspaceId) {
        return save(repository, workspaceId, s -> {
            s.setMoveToReviewWhenReady(true);
            s.setMoveOnClientChanges(true);
            s.setMarkOverdueAndRemind(true);
        });
    }
}
