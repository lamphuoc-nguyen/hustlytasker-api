package xyz.hustlytasker.portal.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.notification.StaffNoticeCapture;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.portal.entity.TaskComment;
import xyz.hustlytasker.portal.repository.TaskCommentRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Catalogue [ADD-11] b (QA VQ-16 review) — a client's portal comment reaches the task's editor and managers: one notice per
 * person (11-G2), English, the task to open, the agency's "Client feedback received" row deciding; never thrown into the
 * comment. UX core-flow BE-FU: an editor who left the board (or whose account is locked) is not told — the managers still
 * are (CO-21) — and the published event carries ids only; the comment, the task and the client are read back (CO-22).
 */
class PortalCommentNotifierTest {

    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final TaskManagerResolver resolver = mock(TaskManagerResolver.class);
    private final ClientRepository clients = mock(ClientRepository.class);
    private final TaskCommentRepository comments = mock(TaskCommentRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final WorkspaceMemberRepository members = mock(WorkspaceMemberRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final StaffNoticeCapture capture = new StaffNoticeCapture();
    private PortalCommentNotifier notifier;
    private Task task;

    @BeforeEach
    void setUp() {
        notifier = new PortalCommentNotifier(publisher, resolver, capture.staffNotifier(), clients, comments, tasks, members,
                users);
        Client acme = new Client();
        acme.setName("Acme");
        when(clients.findByIdAndProfileId(7, "agency-1")).thenReturn(Optional.of(acme));
        task = Task.builder().id("task-1").workspaceId("ws-1").profileId("agency-1").title("Promo")
                .assigneeId("editor-1").managerId("manager-1").assignedById("boss").build();
        when(tasks.findByIdAndWorkspaceId("task-1", "ws-1")).thenAnswer(inv -> Optional.of(task));
        when(resolver.managersOf(any(Task.class))).thenReturn(List.of("manager-1"));
        account("editor-1", UserRole.USER);
        account("admin-1", UserRole.USER);
        when(members.existsByUserIdAndWorkspaceId(anyString(), eq("ws-1"))).thenReturn(true);
        saved("Can the logo be bigger?", null, false, 7);
    }

    private void account(String id, UserRole role) {
        when(users.findById(id)).thenReturn(Optional.of(User.builder().id(id).role(role).build()));
    }

    /** The comment row the listener reads back ({@code c-1} on {@code task-1}). */
    private void saved(String body, String parentId, boolean deleted, Integer clientId) {
        when(comments.findById("c-1")).thenReturn(Optional.of(TaskComment.builder().id("c-1").taskId("task-1")
                .authorType("CLIENT").clientId(clientId).body(body).parentId(parentId).deleted(deleted).build()));
    }

    private static PortalCommentNotifier.ClientCommentPosted posted() {
        return new PortalCommentNotifier.ClientCommentPosted("c-1", "task-1", "ws-1", "agency-1");
    }

    @Test
    void theEditorThenTheManagersHearIt() {
        notifier.onComment(posted());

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
        // Not part of this package's decision: a portal comment keeps today's digest behaviour (only B3 is in-app only).
        assertFalse(n.inAppOnly());
    }

    /** No Manager and no assigner: the resolver's fallback (every active OWNER/ADMIN) is who hears — never nobody. */
    @Test
    void withNoManagerTheAdminsHearIt() {
        task.setAssigneeId(null);
        when(resolver.managersOf(any(Task.class))).thenReturn(List.of("owner-1", "admin-1"));

        notifier.onComment(posted());

        assertEquals(List.of("owner-1", "admin-1"), capture.delivered().stream().map(StaffNotice::userId).toList());
        verify(members, never()).existsByUserIdAndWorkspaceId(any(), any());
    }

    /** 11-G2: an admin who edits their own task is told once. */
    @Test
    void anEditorWhoIsAlsoTheManagerGetsOneNotice() {
        task.setAssigneeId("admin-1");
        when(resolver.managersOf(any(Task.class))).thenReturn(List.of("admin-1"));
        saved("Hello", "c-0", false, 7);

        notifier.onComment(posted());

        List<StaffNotice> sent = capture.delivered();
        assertEquals(1, sent.size());
        assertEquals("Acme replied to a comment", sent.get(0).title());
        assertTrue(sent.get(0).body().startsWith("Acme replied on \"Promo\""), sent.get(0).body());
    }

    @Test
    void anUnknownClientReadsAsTheClient() {
        saved("Hi", null, false, 99);

        notifier.onComment(posted());

        assertEquals("The client left a comment", capture.delivered().get(0).title());
    }

    /** CO-21: removeMember keeps the editor on their tasks — once off the board they hear nothing; the manager still does. */
    @Test
    void anEditorWhoLeftTheBoardIsNotTold_theManagerStillIs() {
        when(members.existsByUserIdAndWorkspaceId("editor-1", "ws-1")).thenReturn(false);

        notifier.onComment(posted());

        assertEquals(List.of("manager-1"), capture.delivered().stream().map(StaffNotice::userId).toList());
    }

    /** CO-21: the same "active member" as TaskManagerResolver — a LOCKED (or CLIENT) account still on the board is not told. */
    @Test
    void aLockedEditorIsNotTold() {
        account("editor-1", UserRole.LOCKED);
        notifier.onComment(posted());
        assertEquals(List.of("manager-1"), capture.delivered().stream().map(StaffNotice::userId).toList());

        account("editor-1", UserRole.CLIENT);
        notifier.onComment(posted());
        assertEquals(List.of("manager-1", "manager-1"), capture.delivered().stream().map(StaffNotice::userId).toList());
    }

    /** CO-22: what the listener reads back — a comment deleted before it runs, or a gone task, tells nobody. */
    @Test
    void aDeletedCommentOrAGoneTaskTellsNobody() {
        saved("Deleted at once", null, true, 7);
        notifier.onComment(posted());
        assertTrue(capture.delivered().isEmpty());

        saved("Task gone", null, false, 7);
        when(tasks.findByIdAndWorkspaceId("task-1", "ws-1")).thenReturn(Optional.empty());
        notifier.onComment(posted());
        assertTrue(capture.delivered().isEmpty());
    }

    /** A comment id that belongs to another task is not this event's comment. */
    @Test
    void aCommentOfAnotherTaskTellsNobody() {
        when(comments.findById("c-1")).thenReturn(Optional.of(TaskComment.builder().id("c-1").taskId("task-9")
                .authorType("CLIENT").clientId(7).body("Elsewhere").build()));

        notifier.onComment(posted());

        assertTrue(capture.delivered().isEmpty());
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
        when(resolver.managersOf(any(Task.class))).thenThrow(new IllegalStateException("db down"));
        notifier.onComment(posted());

        doThrow(new IllegalStateException("bus down")).when(publisher).publishEvent(any(Object.class));
        notifier.posted(Task.builder().id("task-1").workspaceId("ws-1").title("Promo").build(), "c-1", "agency-1");
        verify(publisher).publishEvent(any(Object.class));
    }

    /** CO-22: the event registry keeps what is published — ids only, never the comment text, the client or the title. */
    @Test
    void postedPublishesIdsOnly() {
        Task secretTask = Task.builder().id("task-1").workspaceId("ws-1").profileId("agency-1").title("Secret launch film")
                .assigneeId("editor-1").managerId("manager-1").build();

        notifier.posted(secretTask, "c-7", "agency-1");

        PortalCommentNotifier.ClientCommentPosted expected =
                new PortalCommentNotifier.ClientCommentPosted("c-7", "task-1", "ws-1", "agency-1");
        verify(publisher).publishEvent(eq(expected));
        String json = new ObjectMapper().writeValueAsString(expected);
        assertFalse(json.contains("Secret") || json.contains("editor-1") || json.contains("manager-1"), json);
        verify(comments, never()).findById(anyString());
    }
}
