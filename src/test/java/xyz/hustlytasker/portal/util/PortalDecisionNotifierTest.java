package xyz.hustlytasker.portal.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import xyz.hustlytasker.notification.StaffNoticeCapture;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.portal.event.PortalDecisionNotificationEvent;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §11 rows 11-8 / 11-9 on the client portal (W5-A): one notice per person (11-G2), English, the task to open, the
 * cut named; approving never completes the task — the manager is asked to.
 */
class PortalDecisionNotifierTest {

    private final TaskManagerResolver resolver = mock(TaskManagerResolver.class);
    private final ReviewAssetRepository assets = mock(ReviewAssetRepository.class);
    private final ReviewVersionRepository versions = mock(ReviewVersionRepository.class);
    private final StaffNoticeCapture capture = new StaffNoticeCapture();
    private PortalDecisionNotifier notifier;

    @BeforeEach
    void setUp() {
        notifier = new PortalDecisionNotifier(mock(ApplicationEventPublisher.class), resolver, capture.staffNotifier(),
                assets, versions, Clock.fixed(Instant.parse("2026-10-04T07:00:00Z"), ZoneOffset.UTC));
        when(resolver.managersOf("ws-1", null, "manager-1")).thenReturn(List.of("manager-1"));
        when(assets.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(anyList(), anyList())).thenReturn(List.of(
                ReviewAsset.builder().id("a1").currentVersionId("v3").build()));
        when(versions.findById("v3")).thenReturn(Optional.of(ReviewVersion.builder().id("v3").versionNumber(3).build()));
    }

    private static PortalDecisionNotificationEvent event(PortalDecisionNotificationEvent.Decision decision, String assignee,
                                                         boolean moved) {
        return new PortalDecisionNotificationEvent("task-1", "ws-1", "agency-1", assignee, "manager-1", null, "Promo", decision,
                "link-1", 7, "Acme", null, TaskStatusCatalog.REVIEW_A5,
                moved ? TaskStatusCatalog.REVIEW_A6 : TaskStatusCatalog.REVIEW_A5, moved, false, Instant.now());
    }

    /** 11-9: editor + manager, "open the task to mark it Completed", the cut named, the task to open. */
    @Test
    void anApprovalAsksTheManagerToMarkItCompleted_11_9() {
        notifier.onDecision(event(PortalDecisionNotificationEvent.Decision.APPROVED, "editor-1", false));

        List<StaffNotice> sent = capture.delivered();
        assertEquals(List.of("editor-1", "manager-1"), sent.stream().map(StaffNotice::userId).toList());
        StaffNotice toManager = sent.get(1);
        assertEquals(NotificationType.VIDEO_REVIEW_APPROVED, toManager.type());
        assertEquals("The client approved v3", toManager.title());
        assertEquals("Acme approved v3 of \"Promo\" in the client portal. Open the task to mark it Completed.", toManager.body());
        assertEquals("task-1", toManager.taskId());
        assertNull(toManager.actorId(), "the actor is a client, not a user");
        assertEquals(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED, toManager.matrixEvent());
        assertEquals("agency-1", toManager.profileId());
    }

    /** 11-8: Request changes says where V5 took the task. */
    @Test
    void aRequestForChangesSaysWhereTheTaskWent_11_8() {
        notifier.onDecision(event(PortalDecisionNotificationEvent.Decision.CHANGES_REQUESTED, "editor-1", true));

        StaffNotice n = capture.to("manager-1").get(0);
        assertEquals(NotificationType.VIDEO_CHANGES_REQUESTED, n.type());
        assertEquals("The client requested changes to v3", n.title());
        assertTrue(n.body().endsWith("The task moved to Client requested changes."), n.body());
    }

    /** 11-G2: the editor is also the manager (assigned it to themselves) — one notice. */
    @Test
    void anEditorWhoIsAlsoTheManagerGetsOneNotice_11G2() {
        notifier.onDecision(event(PortalDecisionNotificationEvent.Decision.APPROVED, "manager-1", false));

        assertEquals(1, capture.delivered().size());
    }

    /**
     * QA VQ-16: the Manager picked for the task travels with the decision and is what the manager rule is asked first —
     * the event is built from the task ({@code decided}), the recipients after commit from the event.
     */
    @Test
    void thePickedManagerTravelsWithTheDecision_VQ16() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        PortalDecisionNotifier publishing = new PortalDecisionNotifier(publisher, resolver, capture.staffNotifier(), assets,
                versions, Clock.fixed(Instant.parse("2026-10-04T07:00:00Z"), ZoneOffset.UTC));
        xyz.hustlytasker.task.entity.Task task = xyz.hustlytasker.task.entity.Task.builder().id("task-1").workspaceId("ws-1")
                .profileId("agency-1").assigneeId("editor-1").assignedById("assigner-1").managerId("picked-1").title("Promo")
                .build();
        publishing.decided(task, new PortalDecisionNotifier.Decision(PortalDecisionNotificationEvent.Decision.APPROVED,
                "link-1", 7, "Acme", null, TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.REVIEW_A5, false, false));
        org.mockito.ArgumentCaptor<PortalDecisionNotificationEvent> published =
                org.mockito.ArgumentCaptor.forClass(PortalDecisionNotificationEvent.class);
        org.mockito.Mockito.verify(publisher).publishEvent(published.capture());
        assertEquals("picked-1", published.getValue().managerId());
        assertEquals("assigner-1", published.getValue().assignedById());

        when(resolver.managersOf("ws-1", "picked-1", "assigner-1")).thenReturn(List.of("picked-1"));
        notifier.onDecision(published.getValue());

        assertEquals(List.of("editor-1", "picked-1"), capture.delivered().stream().map(StaffNotice::userId).toList());
    }

    /** 11-G3: a failure while building the notices is logged — never thrown back into anything. */
    @Test
    void aBrokenLookupIsSwallowed_11G3() {
        when(resolver.managersOf(any(), any(), any())).thenThrow(new IllegalStateException("db down"));

        notifier.onDecision(event(PortalDecisionNotificationEvent.Decision.APPROVED, "editor-1", false));

        assertTrue(capture.delivered().isEmpty());
    }
}
