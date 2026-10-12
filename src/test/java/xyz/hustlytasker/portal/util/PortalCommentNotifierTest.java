package xyz.hustlytasker.portal.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.notification.StaffNoticeCapture;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskManagerResolver;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Catalogue [ADD-11] b (QA VQ-16 review) — a client's portal comment reaches the task's editor and managers: one notice per
 * person (11-G2), English, the task to open, the agency's "Client feedback received" row deciding; never thrown into the
 * comment.
 */
class PortalCommentNotifierTest {

    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final TaskManagerResolver resolver = mock(TaskManagerResolver.class);
    private final ClientRepository clients = mock(ClientRepository.class);
    private final StaffNoticeCapture capture = new StaffNoticeCapture();
    private PortalCommentNotifier notifier;

    @BeforeEach
    void setUp() {
        notifier = new PortalCommentNotifier(publisher, resolver, capture.staffNotifier(), clients);
        Client acme = new Client();
        acme.setName("Acme");
        when(clients.findByIdAndProfileId(7, "agency-1")).thenReturn(Optional.of(acme));
    }

    private static PortalCommentNotifier.ClientCommentPosted comment(String assignee, String manager, String assigner,
                                                                     String body, boolean reply) {
        return new PortalCommentNotifier.ClientCommentPosted("c-1", "task-1", "ws-1", "agency-1", assignee, assigner, manager,
                "Promo", 7, "agency-1", body, reply);
    }

    @Test
    void theEditorThenTheManagersHearIt() {
        when(resolver.managersOf("ws-1", "manager-1", "boss")).thenReturn(List.of("manager-1"));

        notifier.onComment(comment("editor-1", "manager-1", "boss", "Can the logo be bigger?", false));

        List<StaffNotice> sent = capture.delivered();
        assertEquals(List.of("editor-1", "manager-1"), sent.stream().map(StaffNotice::userId).toList());
        StaffNotice n = sent.get(1);
        assertEquals(NotificationType.TASK_COMMENT, n.type());
        assertEquals("Acme left a comment", n.title());
        assertEquals("Acme commented on \"Promo\" in the client portal: \"Can the logo be bigger?\"", n.body());
        assertEquals("task-1", n.taskId());
        assertNull(n.actorId(), "the actor is a client, not a user");
        assertEquals(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED, n.matrixEvent());
        assertEquals("agency-1", n.profileId());
    }

    /** No Manager and no assigner: the resolver's fallback (every active OWNER/ADMIN) is who hears — never nobody. */
    @Test
    void withNoManagerTheAdminsHearIt() {
        when(resolver.managersOf("ws-1", null, null)).thenReturn(List.of("owner-1", "admin-1"));

        notifier.onComment(comment(null, null, null, "Hello", false));

        assertEquals(List.of("owner-1", "admin-1"), capture.delivered().stream().map(StaffNotice::userId).toList());
    }

    /** 11-G2: an admin who edits their own task is told once. */
    @Test
    void anEditorWhoIsAlsoTheManagerGetsOneNotice() {
        when(resolver.managersOf("ws-1", "admin-1", null)).thenReturn(List.of("admin-1"));

        notifier.onComment(comment("admin-1", "admin-1", null, "Hello", true));

        List<StaffNotice> sent = capture.delivered();
        assertEquals(1, sent.size());
        assertEquals("Acme replied to a comment", sent.get(0).title());
        assertTrue(sent.get(0).body().startsWith("Acme replied on \"Promo\""), sent.get(0).body());
    }

    @Test
    void anUnknownClientReadsAsTheClient() {
        when(resolver.managersOf(any(), any(), any())).thenReturn(List.of("admin-1"));

        notifier.onComment(new PortalCommentNotifier.ClientCommentPosted("c-1", "task-1", "ws-1", "agency-1", null, null, null,
                "Promo", 99, "agency-1", "Hi", false));

        assertEquals("The client left a comment", capture.delivered().get(0).title());
    }

    @Test
    void aLongCommentIsCutToOneShortLine() {
        String excerpt = PortalCommentNotifier.excerpt("line one\n\n  line two " + "x".repeat(300));

        assertEquals(PortalCommentNotifier.EXCERPT_LENGTH, excerpt.length());
        assertTrue(excerpt.startsWith("line one line two "), excerpt);
        assertTrue(excerpt.endsWith("…"), excerpt);
        assertEquals("short", PortalCommentNotifier.excerpt("  short  "));
    }

    /** §15: a failure while working out the notices is logged — it never reaches the comment. */
    @Test
    void aFailureNeverEscapes() {
        when(resolver.managersOf(any(), any(), any())).thenThrow(new IllegalStateException("db down"));
        notifier.onComment(comment("editor-1", null, null, "Hello", false));

        doThrow(new IllegalStateException("bus down")).when(publisher).publishEvent(any(Object.class));
        notifier.posted(Task.builder().id("task-1").workspaceId("ws-1").title("Promo").build(), "c-1", 7, "agency-1", "Hi",
                false);
        verify(publisher).publishEvent(any(Object.class));
    }
}
