package xyz.hustlytasker.review.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.notification.StaffNoticeCapture;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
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
 * UX core-flow B3 — a client's comment on the task's client review link reaches the editor, then the managers: one notice
 * per person (11-G2), English, the task to open, the agency's "Client feedback received" row deciding, never an email; a
 * burst (same guest, same version, same kind, within 15 minutes) is announced once; never thrown into the comment.
 * BE-REVIEW: an editor who left the board (or whose account is locked) is not told, and the published event carries ids
 * only — the guest's name and text are read from the comment row.
 */
class GuestCommentNotifierTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 10, 21, 14, 0);

    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final ReviewCommentRepository comments = mock(ReviewCommentRepository.class);
    private final ReviewVersionRepository versions = mock(ReviewVersionRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final TaskManagerResolver resolver = mock(TaskManagerResolver.class);
    private final WorkspaceMemberRepository members = mock(WorkspaceMemberRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final StaffNoticeCapture capture = new StaffNoticeCapture();
    private GuestCommentNotifier notifier;
    private Task task;

    @BeforeEach
    void setUp() {
        notifier = new GuestCommentNotifier(publisher, comments, versions, tasks, resolver, capture.reviewStaffNotifier(),
                members, users);
        task = Task.builder().id("task-1").workspaceId("ws-1").profileId("agency-1").title("Promo 30s")
                .assigneeId("editor-1").managerId("manager-1").build();
        when(tasks.findByIdAndWorkspaceId("task-1", "ws-1")).thenReturn(Optional.of(task));
        when(resolver.managersOf(task)).thenReturn(List.of("manager-1"));
        ReviewVersion v2 = new ReviewVersion();
        v2.setVersionNumber(2);
        when(versions.findById("v-2")).thenReturn(Optional.of(v2));
        editorAccount(UserRole.USER);
        when(members.existsByUserIdAndWorkspaceId("editor-1", "ws-1")).thenReturn(true);
        saved("Anna", "Can the logo be bigger?", null, null);
    }

    private void editorAccount(UserRole role) {
        when(users.findById("editor-1")).thenReturn(Optional.of(User.builder().id("editor-1").role(role).build()));
    }

    /** The comment row the listener reads back ({@code c-1}, on v2, guest session {@code g-1}, created at {@link #AT}). */
    private void saved(String guestName, String body, String parentId, LocalDateTime deletedAt) {
        ReviewComment comment = ReviewComment.builder().id("c-1").versionId("v-2").guestSessionId("g-1").guestName(guestName)
                .body(body).parentId(parentId).deletedAt(deletedAt).build();
        comment.setCreatedAt(AT);
        when(comments.findById("c-1")).thenReturn(Optional.of(comment));
    }

    private static GuestCommentNotifier.GuestCommentPosted posted() {
        return new GuestCommentNotifier.GuestCommentPosted("c-1", "task-1", "ws-1");
    }

    @Test
    void theEditorThenTheManagerHearIt_inAppOnly() {
        notifier.onComment(posted());

        List<StaffNotice> sent = capture.delivered();
        assertEquals(List.of("editor-1", "manager-1"), sent.stream().map(StaffNotice::userId).toList());
        StaffNotice n = sent.get(0);
        assertEquals(NotificationType.TASK_COMMENT, n.type());
        assertEquals("Anna left a comment", n.title());
        assertEquals("Anna commented on v2 of \"Promo 30s\" on the client review link: \"Can the logo be bigger?\"", n.body());
        assertEquals("task-1", n.taskId());
        assertNull(n.actorId(), "the actor is a guest, not a user");
        assertFalse(n.email(), "never an email");
        // BE-FU (CO-19): nor in anyone's hourly/daily email digest — every notice of this path is marked in-app only.
        assertTrue(sent.stream().allMatch(StaffNotice::inAppOnly), sent.toString());
        assertEquals(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED, n.matrixEvent());
        assertEquals("agency-1", n.profileId());
    }

    @Test
    void aReplyReadsAsAReply_andAnEditorWhoIsAlsoTheManagerGetsOne() {
        when(resolver.managersOf(task)).thenReturn(List.of("editor-1"));
        saved("Anna", "Yes, about 20%", "c-0", null);

        notifier.onComment(posted());

        List<StaffNotice> sent = capture.delivered();
        assertEquals(1, sent.size());
        assertEquals("Anna replied to a comment", sent.get(0).title());
        assertTrue(sent.get(0).body().startsWith("Anna replied on v2 of \"Promo 30s\""), sent.get(0).body());
    }

    @Test
    void aBurstIsNotAnnouncedAgain_rootsAndRepliesEachTheirOwn() {
        when(comments.countByVersionIdAndGuestSessionIdAndParentIdIsNullAndDeletedAtIsNullAndIdNotAndCreatedAtBetween(
                "v-2", "g-1", "c-1", AT.minusMinutes(15), AT)).thenReturn(1L);

        notifier.onComment(posted());
        assertTrue(capture.delivered().isEmpty(), "another root note from the same guest 15 minutes back: part of a burst");

        saved("Anna", "A reply", "c-0", null);
        notifier.onComment(posted());
        assertEquals(2, capture.delivered().size(), "a reply is its own kind: no earlier reply, so it is announced");
        verify(comments).countByVersionIdAndGuestSessionIdAndParentIdIsNotNullAndDeletedAtIsNullAndIdNotAndCreatedAtBetween(
                "v-2", "g-1", "c-1", AT.minusMinutes(15), AT);
    }

    @Test
    void aCommentWithoutTextEndsAtTheLink_andANamelessGuestIsTheClient() {
        saved("  ", null, null, null);

        notifier.onComment(posted());

        StaffNotice n = capture.delivered().get(0);
        assertEquals("The client left a comment", n.title());
        assertEquals("The client commented on v2 of \"Promo 30s\" on the client review link.", n.body());
    }

    @Test
    void aDeletedCommentOrAGoneTaskTellsNobody() {
        saved("Anna", "Deleted at once", null, AT.plusMinutes(1));
        notifier.onComment(posted());
        assertTrue(capture.delivered().isEmpty());

        saved("Anna", "Task gone", null, null);
        when(tasks.findByIdAndWorkspaceId("task-1", "ws-1")).thenReturn(Optional.empty());
        notifier.onComment(posted());
        assertTrue(capture.delivered().isEmpty());
    }

    /** BE-REVIEW: removeMember keeps the editor on their tasks — once off the board they hear nothing; the manager still does. */
    @Test
    void anEditorWhoLeftTheBoardIsNotTold_theManagerStillIs() {
        when(members.existsByUserIdAndWorkspaceId("editor-1", "ws-1")).thenReturn(false);

        notifier.onComment(posted());

        assertEquals(List.of("manager-1"), capture.delivered().stream().map(StaffNotice::userId).toList());
    }

    /** Same "active member" as TaskManagerResolver: a LOCKED (or CLIENT) account still on the board is not told. */
    @Test
    void aLockedEditorIsNotTold() {
        editorAccount(UserRole.LOCKED);
        notifier.onComment(posted());
        assertEquals(List.of("manager-1"), capture.delivered().stream().map(StaffNotice::userId).toList());

        editorAccount(UserRole.CLIENT);
        notifier.onComment(posted());
        assertEquals(List.of("manager-1", "manager-1"), capture.delivered().stream().map(StaffNotice::userId).toList());
    }

    @Test
    void aTaskWithNoEditorTellsTheManagersOnly() {
        task.setAssigneeId(null);

        notifier.onComment(posted());

        assertEquals(List.of("manager-1"), capture.delivered().stream().map(StaffNotice::userId).toList());
        verify(members, never()).existsByUserIdAndWorkspaceId(any(), any());
    }

    @Test
    void aLongCommentIsCutToOneShortLine() {
        String excerpt = GuestCommentNotifier.excerpt("line one\n\n  line two " + "x".repeat(300));

        assertEquals(GuestCommentNotifier.EXCERPT_LENGTH, excerpt.length());
        assertTrue(excerpt.startsWith("line one line two "), excerpt);
        assertTrue(excerpt.endsWith("…"), excerpt);
    }

    /** §15: a failure while working out the notices is logged — it never reaches the comment. */
    @Test
    void aFailureNeverEscapes() {
        when(resolver.managersOf(any(Task.class))).thenThrow(new IllegalStateException("db down"));
        notifier.onComment(posted());

        doThrow(new IllegalStateException("bus down")).when(publisher).publishEvent(any(Object.class));
        ReviewComment comment = ReviewComment.builder().id("c-9").versionId("v-2").guestSessionId("g-1").body("Hi").build();
        notifier.posted("task-1", "ws-1", comment);
        verify(publisher).publishEvent(any(Object.class));
    }

    /** BE-REVIEW: the event registry keeps what is published — ids only, never the guest's name or the comment text. */
    @Test
    void postedPublishesIdsOnly() {
        ReviewComment comment = ReviewComment.builder().id("c-7").versionId("v-2").parentId("c-1").guestSessionId("g-1")
                .guestName("Anna Secret").body("Private remark about the brand").build();

        notifier.posted("task-1", "ws-1", comment);

        GuestCommentNotifier.GuestCommentPosted expected = new GuestCommentNotifier.GuestCommentPosted("c-7", "task-1", "ws-1");
        verify(publisher).publishEvent(eq(expected));
        String json = new ObjectMapper().writeValueAsString(expected);
        assertFalse(json.contains("Anna") || json.contains("Private remark"), json);
        verify(tasks, never()).findByIdAndWorkspaceId(anyString(), anyString());
    }
}
