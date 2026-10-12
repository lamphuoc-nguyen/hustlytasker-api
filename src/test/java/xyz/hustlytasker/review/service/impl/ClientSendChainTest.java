package xyz.hustlytasker.review.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.event.TaskSentToClientEvent;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.TaskSyncService.ParentAdvance;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.entity.ProductLinkSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §9.4 / T1 (W3-A) — the send chain's decisions without Docker: the delivery-link rule, the order "lock → CAS →
 * link" (a lost CAS writes nothing), which cuts go (the on-screen one, or the whole parent), the admin's A5 move, and T1's
 * table (AC28, AC29, AC30, R7 lost lock, failures never thrown). The database paths are pinned by ClientSendIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientSendChainTest {

    private static final String WS = "ws-1";
    private static final String TASK = "task-1";
    private static final String ADMIN = "admin-1";
    private static final String EDITOR = "editor-1";
    private static final String MANAGER = "manager-1";
    private static final String BASE = "http://localhost:3000";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 10, 10, 18, 0);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 4, 8, 0);

    @Mock private ReviewAssetRepository assetRepository;
    @Mock private ReviewVersionRepository versionRepository;
    @Mock private ReviewActivityRepository activityRepository;
    @Mock private ShareLinkRepository shareLinkRepository;
    @Mock private ShareLinkItemRepository shareLinkItemRepository;
    @Mock private TaskRepository taskRepository;
    @Mock private TaskStatusRecorder taskStatusRecorder;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private ReviewSendPolicy reviewSendPolicy;
    @Mock private AutomationSwitches automationSwitches;
    @Mock private TaskManagerResolver taskManagerResolver;
    @Mock private ReviewStaffNotifier staffNotifier;
    @Spy private ReviewProperties reviewProperties = new ReviewProperties();
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private EntityManager entityManager;
    @Mock private Clock clock;
    // W5-A: the editor's "sent to the client" notice (11-6) is the shared builder's, sent through the task module's door.
    @Mock private xyz.hustlytasker.task.util.TaskStaffNotifier taskStaffNotifier;

    @InjectMocks
    private ClientSendChain chain;

    private Task task;
    private final List<ReviewAsset> outputs = new ArrayList<>();

    @BeforeEach
    void wireTheSharedNotices() {
        org.springframework.test.util.ReflectionTestUtils.setField(chain, "taskStatusNotices",
                new xyz.hustlytasker.task.util.TaskStatusNotices(taskManagerResolver, taskStaffNotifier,
                        org.mockito.Mockito.mock(xyz.hustlytasker.task.repository.TaskStatusHistoryRepository.class),
                        org.mockito.Mockito.mock(xyz.hustlytasker.user.repository.UserRepository.class), eventPublisher, clock));
        when(assetRepository.findAllById(org.mockito.ArgumentMatchers.anyIterable())).thenAnswer(inv -> {
            List<String> ids = new ArrayList<>();
            ((Iterable<String>) inv.getArgument(0)).forEach(ids::add);
            return outputs.stream().filter(o -> ids.contains(o.getId())).toList();
        });
    }

    /** 11-6: what the editor was told through the task module's door (one call per send). */
    @SuppressWarnings("unchecked")
    private List<xyz.hustlytasker.task.util.TaskStaffNotifier.Notice> editorNotices() {
        ArgumentCaptor<Collection<xyz.hustlytasker.task.util.TaskStaffNotifier.Notice>> sent =
                ArgumentCaptor.forClass(Collection.class);
        verify(taskStaffNotifier, org.mockito.Mockito.atLeastOnce()).send(sent.capture());
        return sent.getAllValues().stream().flatMap(Collection::stream).toList();
    }

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW.toInstant(ZoneOffset.UTC));
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(taskRepository.findById(TASK)).thenAnswer(inv -> Optional.of(task));
        when(taskRepository.findByIdAndWorkspaceId(TASK, WS)).thenAnswer(inv -> Optional.of(task));
        when(taskRepository.casSendToClient(eq(TASK), anyString(), anyString(), any(), any(), anyInt())).thenReturn(1);
        when(assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(List.of(WS), List.of(TASK)))
                .thenAnswer(inv -> List.copyOf(outputs));
        liveLinks(List.of());
        when(shareLinkRepository.saveAndFlush(any(ShareLink.class))).thenAnswer(inv -> {
            ShareLink l = inv.getArgument(0);
            l.setId("share-new");
            return l;
        });
        when(shareLinkRepository.findBySlug(anyString())).thenReturn(Optional.empty());
        when(taskStatusRecorder.skipped(any(), any())).thenReturn(true);
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of(MANAGER, EDITOR));
        when(automationSwitches.t1(WS)).thenReturn(true);
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN, WS)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN).workspaceId(WS).role(WorkspaceRole.ADMIN).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(EDITOR, WS)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR).workspaceId(WS).role(WorkspaceRole.MEMBER).build()));
        when(reviewSendPolicy.maySendToClient(eq(ADMIN), eq(true), any())).thenReturn(true);
        when(reviewSendPolicy.maySendToClient(eq(EDITOR), eq(false), any())).thenReturn(false);
    }

    private Task task(String status, TaskKind kind, String productLink) {
        task = Task.builder().id(TASK).workspaceId(WS).title("Promo").status(status).kind(kind).assigneeId(EDITOR)
                .assignedById(MANAGER).deadline(DEADLINE).productLink(productLink).version(7).isArchived(false).build();
        return task;
    }

    /** The task's non-revoked client links as the send reads them — newest first. */
    private void liveLinks(List<ShareLink> newestFirst) {
        when(shareLinkRepository.findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(
                WS, TASK, "CLIENT_BOARD")).thenReturn(newestFirst);
    }

    private ReviewAsset output(String id, String statusId, ReviewPipelineStatus head) {
        ReviewAsset asset = ReviewAsset.builder().id(id).workspaceId(WS).taskId(TASK).statusId(statusId)
                .currentVersionId(head == null ? null : "v-" + id).build();
        outputs.add(asset);
        if (head != null) {
            when(versionRepository.findByWorkspaceIdAndIdIn(eq(WS), anyCollection())).thenAnswer(inv -> outputs.stream()
                    .filter(o -> o.getCurrentVersionId() != null)
                    .map(o -> ReviewVersion.builder().id(o.getCurrentVersionId()).assetId(o.getId())
                            .pipelineStatus(o.getId().endsWith("-processing") ? ReviewPipelineStatus.PROCESSING
                                    : ReviewPipelineStatus.READY)
                            .build())
                    .toList());
        }
        when(assetRepository.findByIdAndDeletedAtIsNull(id)).thenReturn(Optional.of(asset));
        return asset;
    }

    private TaskStatusChange changedRow() {
        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).changed(row.capture());
        return row.getValue();
    }

    private TaskStatusChange skippedRow(SkipReason reason) {
        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).skipped(row.capture(), eq(reason));
        return row.getValue();
    }

    private TaskSentToClientEvent sentEvent() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(events.capture());
        return (TaskSentToClientEvent) events.getAllValues().stream()
                .filter(TaskSentToClientEvent.class::isInstance).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private List<ReviewStaffNotifier.Notice> notices() {
        ArgumentCaptor<Collection<ReviewStaffNotifier.Notice>> sent = ArgumentCaptor.forClass(Collection.class);
        verify(staffNotifier, org.mockito.Mockito.atLeastOnce()).send(sent.capture());
        return sent.getAllValues().stream().flatMap(Collection::stream).toList();
    }

    // ================================================================================ §9.4 the delivery link

    /** §9.4: empty → the review link; a link a MANAGER typed stays; an old review link of THIS task is refreshed. */
    @Test
    void theDeliveryLinkIsFilledOnlyWhenEmptyOrAnOldReviewLinkOfThisTask() {
        String fresh = BASE + "/r/new-slug";
        ClientSendChain.Delivery review = new ClientSendChain.Delivery(fresh, ProductLinkSource.REVIEW_LINK);
        assertEquals(review, chain.deliveryLink(TASK, null, true, "new-slug"));
        assertEquals(review, chain.deliveryLink(TASK, "  ", true, "new-slug"));
        assertEquals(new ClientSendChain.Delivery("https://drive.google.com/file/d/abc/view", ProductLinkSource.MANAGER),
                chain.deliveryLink(TASK, "https://drive.google.com/file/d/abc/view", true, "new-slug"));

        // An old link of this task — any base (the portal moved), query or trailing slash included.
        when(shareLinkRepository.findBySlug("old-slug")).thenReturn(Optional.of(ShareLink.builder().slug("old-slug")
                .taskId(TASK).build()));
        assertEquals(review, chain.deliveryLink(TASK, "https://old-portal.example/r/old-slug/?x=1", true, "new-slug"));
        // Our portal, a slug that no longer resolves: still ours.
        assertEquals(review, chain.deliveryLink(TASK, BASE + "/r/gone", true, "new-slug"));
        // Another task's review link, or a third-party URL with "/r/" in it: a manager typed it on purpose.
        when(shareLinkRepository.findBySlug("other-task")).thenReturn(Optional.of(ShareLink.builder().slug("other-task")
                .taskId("task-2").build()));
        assertEquals(BASE + "/r/other-task", chain.deliveryLink(TASK, BASE + "/r/other-task", true, "new-slug").link());
        assertEquals("https://vimeo.example/r/xyz", chain.deliveryLink(TASK, "https://vimeo.example/r/xyz", true, "new-slug").link());
    }

    /**
     * §9.4 (W3 fix, V69): the editor's own "submit by link" — and a link from before V69, whose writer nobody knows —
     * is not a manager's typed link: the send replaces it with the review link, so the client's "View delivery" opens the
     * cut that was sent, not the editor's raw link.
     */
    @Test
    void theEditorsSubmittedLinkIsReplacedByTheReviewLink() {
        assertEquals(new ClientSendChain.Delivery(BASE + "/r/new-slug", ProductLinkSource.REVIEW_LINK),
                chain.deliveryLink(TASK, "https://drive.google.com/editor-render", false, "new-slug"));

        task(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, "https://drive.google.com/editor-render");
        task.setProductLinkSource(ProductLinkSource.EDITOR);
        ReviewAsset cut = output("cut", null, ReviewPipelineStatus.READY);

        ClientSendChain.Sent sent = chain.approveAndSend(ADMIN, cut, task, null);

        verify(taskRepository).casSendToClient(TASK, TaskStatusCatalog.REVIEW_A5, "AWAITING",
                BASE + "/r/" + sent.link().getSlug(), ProductLinkSource.REVIEW_LINK, 7);
    }

    // ================================================================================ V4 approve & send

    /** AC9: A4 → A5 with the mark and a new link in ONE CAS, the cut on the link, the editor told, guests emailed after. */
    @Test
    void ac9_approveAndSendPutsTheCutOnANewLinkAndMarksTheTaskInOneCas() {
        task(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, null);
        ReviewAsset cut = output("cut", null, ReviewPipelineStatus.READY);

        ClientSendChain.Sent sent = chain.approveAndSend(ADMIN, cut, task, null);

        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casSendToClient(eq(TASK), eq(TaskStatusCatalog.REVIEW_A5), eq("AWAITING"), link.capture(),
                eq(ProductLinkSource.REVIEW_LINK), eq(7));
        assertTrue(link.getValue().startsWith(BASE + "/r/"), link.getValue());
        assertEquals(link.getValue(), BASE + "/r/" + sent.link().getSlug(), "the delivery link is the link the client got");
        verify(shareLinkRepository, org.mockito.Mockito.atLeastOnce()).acquireAdvisoryLock("review:share:" + TASK);
        verify(shareLinkItemRepository).insertIfAbsentForAsset(anyString(), eq("share-new"), eq("cut"));
        verify(assetRepository, never()).setStatus(anyString(), any());
        TaskStatusChange row = changedRow();
        assertEquals(TaskStatusCatalog.REVIEW_A4, row.from());
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.to());
        assertEquals(TaskStatusHistory.Trigger.GUIDED_BUTTON, row.trigger());
        assertEquals(ADMIN, row.actorUserId());
        assertNull(row.switchCode());
        assertEquals(List.of("cut"), sentEvent().assetIds());
        // W5-A: the ONE "sent to the client" moment carries what the client now sees and how it was sent.
        assertEquals(List.of("v-cut"), sentEvent().versionIds());
        assertEquals(TaskStatusHistory.Trigger.GUIDED_BUTTON, sentEvent().trigger());
        assertNull(sentEvent().switchCode());
        assertEquals(ADMIN, sentEvent().actorUserId());
        // W5-D: the task's version after the send names this send — the client's READY_FOR_REVIEW key.
        assertEquals(7, sentEvent().taskVersion());
        // 11-6: the editor, in-app, once per send, the task to open; the agency's "client approval requested" row decides.
        List<xyz.hustlytasker.task.util.TaskStaffNotifier.Notice> notices = editorNotices();
        assertEquals(1, notices.size());
        assertEquals(EDITOR, notices.get(0).userId());
        assertEquals(ClientSendChain.TITLE_SENT, notices.get(0).title());
        assertEquals(TASK, notices.get(0).taskId());
        assertEquals(ADMIN, notices.get(0).actorId());
        assertEquals(xyz.hustlytasker.notification.service.AgencyNotificationEvent.CLIENT_APPROVAL_REQUESTED,
                notices.get(0).matrixEvent());
        assertEquals("\"Promo\" was sent to the client for review. The task moved to Sent to client.",
                notices.get(0).body());
        verify(staffNotifier, never()).send(any());
    }

    /** §9.4: the live link is reused (one link per task) and a delivery link a manager typed stays. */
    @Test
    void aLiveLinkIsReusedAndATypedDeliveryLinkStays() {
        task(TaskStatusCatalog.REVIEW_A7, TaskKind.MEDIA, "https://drive.google.com/x");
        task.setProductLinkSource(ProductLinkSource.MANAGER);
        ReviewAsset cut = output("cut", null, ReviewPipelineStatus.READY);
        liveLinks(List.of(ShareLink.builder().id("share-live").slug("live-slug").taskId(TASK).build()));

        ClientSendChain.Sent sent = chain.approveAndSend(ADMIN, cut, task, null);

        verify(taskRepository).casSendToClient(TASK, TaskStatusCatalog.REVIEW_A5, "AWAITING", "https://drive.google.com/x",
                ProductLinkSource.MANAGER, 7);
        assertEquals("share-live", sent.link().getId());
        verify(shareLinkRepository, never()).saveAndFlush(any(ShareLink.class));
        verify(shareLinkRepository, never()).setRevoked(anyString(), any(), any());
        assertEquals("live-slug", sentEvent().shareSlug());
    }

    /** AC9 "link khách mở được": an expired link is revoked and replaced — the slug in the delivery link is the new one. */
    @Test
    void anExpiredLinkIsReplacedNotMailedAgain() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, null);
        ReviewAsset cut = output("cut", null, ReviewPipelineStatus.READY);
        liveLinks(List.of(ShareLink.builder().id("share-old").slug("old").taskId(TASK).expiresAt(NOW.minusDays(1)).build()));

        ClientSendChain.Sent sent = chain.approveAndSend(ADMIN, cut, task, null);

        verify(shareLinkRepository).setRevoked(eq("share-old"), any(), any());
        assertEquals("share-new", sent.link().getId());
        verify(taskRepository).casSendToClient(TASK, TaskStatusCatalog.REVIEW_A5, "AWAITING",
                BASE + "/r/" + sent.link().getSlug(), ProductLinkSource.REVIEW_LINK, 7);
    }

    /**
     * W3 fix (defence in depth): two live client links of one task (an old one revived by hand before un-revoking was
     * refused) used to make the single-row lookup throw on every send — now the newest is the one, the other is revoked.
     */
    @Test
    void aSecondLiveClientLinkIsRevokedAndTheNewestReused() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, null);
        ReviewAsset cut = output("cut", null, ReviewPipelineStatus.READY);
        liveLinks(List.of(ShareLink.builder().id("share-newest").slug("newest").taskId(TASK).build(),
                ShareLink.builder().id("share-revived").slug("revived").taskId(TASK).build()));

        ClientSendChain.Sent sent = chain.approveAndSend(ADMIN, cut, task, null);

        assertEquals("share-newest", sent.link().getId());
        verify(shareLinkRepository).setRevoked(eq("share-revived"), any(), any());
        verify(shareLinkRepository, never()).setRevoked(eq("share-newest"), any(), any());
        verify(shareLinkRepository, never()).saveAndFlush(any(ShareLink.class));
    }

    /**
     * §9.4 / R5 (W3 fix): the send reads the outputs under its locks — the advisory lock first, then each output's row
     * lock in id order, re-read — and refuses when the head is no longer the version the reviewer had on screen.
     */
    @Test
    void theSendLocksTheOutputsAndRefusesAHeadNobodyReviewed() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        ReviewAsset second = output("b-out", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        ReviewAsset first = output("a-out", null, ReviewPipelineStatus.READY);
        // A READY that committed while the reviewer looked: the re-read under the lock sees the new head.
        org.mockito.Mockito.doAnswer(inv -> {
            ReviewAsset locked = inv.getArgument(0);
            if (locked.getId().equals("a-out")) {
                locked.setCurrentVersionId("v-a-out-3");
            }
            return null;
        }).when(entityManager).refresh(any(ReviewAsset.class), eq(LockModeType.PESSIMISTIC_WRITE));

        assertEquals(ErrorCode.REVIEW_SEND_HEAD_CHANGED, assertThrows(AppException.class,
                () -> chain.approveAndSend(ADMIN, first, task, "v-a-out")).getErrorCode());
        verify(taskRepository, never()).casSendToClient(anyString(), anyString(), anyString(), any(), any(), anyInt());

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(shareLinkRepository, entityManager);
        order.verify(shareLinkRepository).acquireAdvisoryLock("review:share:" + TASK);
        order.verify(entityManager).refresh(first, LockModeType.PESSIMISTIC_WRITE);
        order.verify(entityManager).refresh(second, LockModeType.PESSIMISTIC_WRITE);

        // The head the reviewer did see goes (and the approved sibling with it — the whole parent).
        chain.approveAndSend(ADMIN, first, task, "v-a-out-3");
        assertEquals(List.of("a-out", "b-out"), sentEvent().assetIds());
    }

    /** An output binned while the reviewer looked at it is not sent — the same answer as a missing one. */
    @Test
    void anOutputBinnedMeanwhileIsNotSent() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, null);
        ReviewAsset cut = output("cut", null, ReviewPipelineStatus.READY);
        org.mockito.Mockito.doAnswer(inv -> {
            ((ReviewAsset) inv.getArgument(0)).setDeletedAt(NOW);
            return null;
        }).when(entityManager).refresh(any(ReviewAsset.class), eq(LockModeType.PESSIMISTIC_WRITE));

        assertEquals(ErrorCode.REVIEW_ACCESS_DENIED, assertThrows(AppException.class,
                () -> chain.approveAndSend(ADMIN, cut, task, null)).getErrorCode());
        verify(taskRepository, never()).casSendToClient(anyString(), anyString(), anyString(), any(), any(), anyInt());
    }

    /** AC19 / R7: the CAS lost — nothing was written (no link, no row, no notice), the second manager hears it plainly. */
    @Test
    void ac19_theLoserOfTwoSendsGetsAClearErrorAndNothingIsWritten() {
        task(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, null);
        ReviewAsset cut = output("cut", null, ReviewPipelineStatus.READY);
        when(taskRepository.casSendToClient(eq(TASK), anyString(), anyString(), any(), any(), anyInt())).thenReturn(0);
        Task winner = Task.builder().id(TASK).workspaceId(WS).status(TaskStatusCatalog.REVIEW_A5).version(8).build();
        Task sentByTheOther = task;
        when(taskRepository.findById(TASK)).thenReturn(Optional.of(winner));

        AppException e = assertThrows(AppException.class, () -> chain.approveAndSend(ADMIN, cut, sentByTheOther, null));
        assertEquals(ErrorCode.REVIEW_TASK_ALREADY_SENT, e.getErrorCode());
        verify(taskStatusRecorder, never()).changed(any());
        verify(shareLinkRepository, never()).saveAndFlush(any(ShareLink.class));
        verify(shareLinkItemRepository, never()).insertIfAbsentForAsset(anyString(), anyString(), anyString());
        verify(eventPublisher, never()).publishEvent(any());

        // Lost to something else (a title edit): the generic "reload".
        when(taskRepository.findById(TASK)).thenReturn(Optional.of(
                Task.builder().id(TASK).workspaceId(WS).status(TaskStatusCatalog.REVIEW_A4).version(8).build()));
        assertEquals(ErrorCode.TASK_VERSION_CONFLICT,
                assertThrows(AppException.class, () -> chain.approveAndSend(ADMIN, cut, sentByTheOther, null)).getErrorCode());
    }

    /** Item 3: Approve & send on a parent whose OTHER outputs are approved sends the whole parent (T1's shape), T1 off. */
    @Test
    void approveAndSendOnAParentWhoseOtherOutputsAreApprovedSendsEveryOutput() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        output("wide", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        output("square", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        ReviewAsset vertical = output("vertical", null, ReviewPipelineStatus.READY);
        when(automationSwitches.t1(WS)).thenReturn(false);

        chain.approveAndSend(ADMIN, vertical, task, null);

        assertEquals(List.of("vertical", "square", "wide"), sentEvent().assetIds(), "on-screen first, then the others oldest first");
        for (String id : List.of("wide", "square", "vertical")) {
            verify(shareLinkItemRepository).insertIfAbsentForAsset(anyString(), eq("share-new"), eq(id));
            verify(assetRepository).setStatus(id, null);
        }
        assertEquals(ClientSendChain.REASON_WHOLE_PARENT, changedRow().reason());
    }

    /** Item 3 / Q1-B: an output still unapproved — only the cut on screen goes, the task follows it. */
    @Test
    void approveAndSendOnAParentWithAnUnapprovedOutputSendsOnlyTheCutOnScreen() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        output("wide", null, ReviewPipelineStatus.READY);
        ReviewAsset vertical = output("vertical", null, ReviewPipelineStatus.READY);

        chain.approveAndSend(ADMIN, vertical, task, null);

        assertEquals(List.of("vertical"), sentEvent().assetIds());
        verify(assetRepository, never()).setStatus(anyString(), any());
        assertNull(changedRow().reason());
    }

    // ================================================================================ port: the admin's move into A5

    /** Item 4: the admin's A5 sends the finished cuts only; history keeps the caller's trigger; the editor is told by TaskService. */
    @Test
    void anAdminsMoveIntoA5SendsTheFinishedCuts() {
        task(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, null);
        output("ready", null, ReviewPipelineStatus.READY);
        output("cut-processing", null, ReviewPipelineStatus.PROCESSING);
        output("no-head", null, null);

        Task sent = chain.sendOnStatusMove(ADMIN, task, 7, "https://typed.example/cut", true,
                TaskStatusChange.builder().trigger(TaskStatusHistory.Trigger.BULK).actorUserId(ADMIN).build());

        assertEquals(task, sent);
        assertEquals(List.of("ready"), sentEvent().assetIds());
        verify(taskRepository).casSendToClient(TASK, TaskStatusCatalog.REVIEW_A5, "AWAITING", "https://typed.example/cut",
                ProductLinkSource.MANAGER, 7);
        assertEquals(TaskStatusHistory.Trigger.BULK, changedRow().trigger());
        assertEquals(TaskStatusHistory.Trigger.BULK, sentEvent().trigger());
        // 11-6: the status move tells the editor itself (with the admin's note) — the chain stays silent, one per send.
        verify(staffNotifier, never()).send(any());
        verify(taskStaffNotifier, never()).send(any());
    }

    /** §9.4 (V69): the link the move carries is the editor's own submission — the admin's send replaces it. */
    @Test
    void anAdminsMoveIntoA5ReplacesALinkNoManagerTyped() {
        task(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, "https://drive.google.com/editor-render");
        output("ready", null, ReviewPipelineStatus.READY);

        chain.sendOnStatusMove(ADMIN, task, 7, "https://drive.google.com/editor-render", false,
                TaskStatusChange.builder().build());

        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casSendToClient(eq(TASK), eq(TaskStatusCatalog.REVIEW_A5), eq("AWAITING"), link.capture(),
                eq(ProductLinkSource.REVIEW_LINK), eq(7));
        assertTrue(link.getValue().startsWith(BASE + "/r/"), link.getValue());
    }

    @Test
    void anAdminsMoveIntoA5WithNothingFinishedIsRefusedAndWritesNothing() {
        task(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, null);
        output("cut-processing", null, ReviewPipelineStatus.PROCESSING);

        assertEquals(ErrorCode.TASK_CLIENT_REVIEW_NOTHING_TO_SEND, assertThrows(AppException.class,
                () -> chain.sendOnStatusMove(ADMIN, task, 7, null, false, TaskStatusChange.builder().build())).getErrorCode());
        verify(taskRepository, never()).casSendToClient(anyString(), anyString(), anyString(), any(), any(), anyInt());
        // W3 fix: the outputs are read under the send's locks (taken first), so the refusal comes after them — and rolls
        // back with the caller's transaction like any refusal; nothing was written.
        verify(shareLinkRepository, never()).saveAndFlush(any(ShareLink.class));
        verify(taskStatusRecorder, never()).changed(any());
    }

    @Test
    void anAdminsMoveIntoA5OfAFullyApprovedParentResetsTheDecisions_andALostCasIsAConflict() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        output("wide", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        output("vertical", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);

        chain.sendOnStatusMove(ADMIN, task, 7, null, false, TaskStatusChange.builder().build());
        verify(assetRepository).setStatus("wide", null);
        verify(assetRepository).setStatus("vertical", null);

        when(taskRepository.casSendToClient(eq(TASK), anyString(), anyString(), any(), any(), anyInt())).thenReturn(0);
        assertEquals(ErrorCode.TASK_VERSION_CONFLICT, assertThrows(AppException.class,
                () -> chain.sendOnStatusMove(ADMIN, task, 6, null, false, TaskStatusChange.builder().build())).getErrorCode());
    }

    // ================================================================================ T1

    /** AC30: T1 off — nothing happens, the task follows whichever cut is sent. */
    @Test
    void ac30_withT1OffTheParentIsNotAdvanced() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        output("wide", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        when(automationSwitches.t1(WS)).thenReturn(false);

        assertEquals(ParentAdvance.NOT_APPLICABLE, chain.advanceParent(ADMIN, "wide"));
        verify(taskRepository, never()).casSendToClient(anyString(), anyString(), anyString(), any(), any(), anyInt());
        verify(taskStatusRecorder, never()).skipped(any(), any());
    }

    @Test
    void t1WaitsWhileAnOutputIsStillUnapproved() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        output("wide", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        output("vertical", null, ReviewPipelineStatus.READY);

        assertEquals(ParentAdvance.OUTPUTS_PENDING, chain.advanceParent(ADMIN, "wide"));
        verify(shareLinkRepository, org.mockito.Mockito.atLeastOnce()).acquireAdvisoryLock("review:share:" + TASK);
    }

    /** AC28: the last output approved by an admin — the parent goes to A5 with every output on one link, decisions reset. */
    @Test
    void ac28_t1SendsTheWholeParentWhenTheLastApproverMaySend() {
        task(TaskStatusCatalog.REVIEW_A4, TaskKind.PARENT, null);
        output("a", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        output("b", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        output("c", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);

        assertEquals(ParentAdvance.SENT, chain.advanceParent(ADMIN, "c"));

        assertEquals(List.of("c", "a", "b"), sentEvent().assetIds());
        for (String id : List.of("a", "b", "c")) {
            verify(shareLinkItemRepository).insertIfAbsentForAsset(anyString(), eq("share-new"), eq(id));
            verify(assetRepository).setStatus(id, null);
        }
        TaskStatusChange row = changedRow();
        assertEquals(TaskStatusHistory.SwitchCode.T1, row.switchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, row.actorType());
        assertEquals(ADMIN, row.actorUserId());
        assertEquals(ClientSendChain.REASON_ADVANCE_PARENT, row.reason());
        assertEquals(TaskStatusCatalog.REVIEW_A4, row.from());
        verify(transactionManager).commit(any());
        // W5-A: ONE event and ONE editor notice for the whole parent (3 outputs), saying how many videos went.
        assertEquals(TaskStatusHistory.SwitchCode.T1, sentEvent().switchCode());
        assertEquals(List.of("v-c", "v-a", "v-b"), sentEvent().versionIds());
        List<xyz.hustlytasker.task.util.TaskStaffNotifier.Notice> notices = editorNotices();
        assertEquals(1, notices.size());
        assertTrue(notices.get(0).body().contains("(3 videos)"), notices.get(0).body());
    }

    /**
     * AC29 / R11: the last approver may not send — nothing moves, one NOT_PERMITTED skip row (keyed, R8), the approver is
     * told someone with the right must send, the managers that the parent is ready; never twice for the same cuts.
     */
    @Test
    void ac29_t1WithoutTheRightToSendMovesNothingAndTellsTheApproverAndTheManagers() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        output("a", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        output("b", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);

        assertEquals(ParentAdvance.NEEDS_SENDER, chain.advanceParent(EDITOR, "b"));

        verify(taskRepository, never()).casSendToClient(anyString(), anyString(), anyString(), any(), any(), anyInt());
        TaskStatusChange skip = skippedRow(SkipReason.NOT_PERMITTED);
        assertEquals(TaskStatusHistory.SwitchCode.T1, skip.switchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A5, skip.to());
        assertEquals(EDITOR, skip.actorUserId());
        assertTrue(skip.eventKey().startsWith("needsSender:" + EDITOR + ":"), skip.eventKey());
        List<ReviewStaffNotifier.Notice> notices = notices();
        assertEquals(Map.of(EDITOR, ClientSendChain.TITLE_NEEDS_SENDER, MANAGER, ClientSendChain.TITLE_READY_TO_SEND),
                Map.of(notices.get(0).userId(), notices.get(0).title(), notices.get(1).userId(), notices.get(1).title()));
        assertEquals(2, notices.size(), "the approver once, each manager once (the approver is not told twice)");
        // 11-7: the approver's notice is the system's, so 11-G1 (never the actor) does not drop it; English text.
        assertNull(notices.get(0).actorId());
        assertEquals(TASK, notices.get(0).taskId());
        assertTrue(notices.get(0).body().contains("Approve & send"), notices.get(0).body());

        // R8: the same approval of the same cuts again — the row is a duplicate, so nobody is told again.
        when(taskStatusRecorder.skipped(any(), any())).thenReturn(false);
        assertEquals(ParentAdvance.NEEDS_SENDER, chain.advanceParent(EDITOR, "b"));
        verify(staffNotifier, times(1)).send(any());
    }

    /** R7: T1 lost its CAS — quietly skipped and recorded; the approval (already committed) is untouched. */
    @Test
    void t1LostItsCasIsSkippedAndRecordedNeverThrown() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        output("a", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        when(taskRepository.casSendToClient(eq(TASK), anyString(), anyString(), any(), any(), anyInt())).thenReturn(0);

        assertEquals(ParentAdvance.SKIPPED, chain.advanceParent(ADMIN, "a"));

        TaskStatusChange skip = skippedRow(SkipReason.LOST_OPTIMISTIC_LOCK);
        assertEquals(TaskStatusHistory.SwitchCode.T1, skip.switchCode());
        verify(assetRepository, never()).setStatus(anyString(), any());
        verify(shareLinkRepository, never()).saveAndFlush(any(ShareLink.class));
    }

    /** §15 / principle 6: any failure inside T1 rolls back T1 only, is recorded as OTHER, and is never thrown. */
    @Test
    void aFailureInsideT1IsRecordedAndNeverThrown() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, null);
        output("a", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        when(shareLinkItemRepository.existsByShareLinkIdAndAssetId(anyString(), anyString())).thenReturn(false);
        org.mockito.Mockito.doThrow(new IllegalStateException("boom"))
                .when(shareLinkItemRepository).insertIfAbsentForAsset(anyString(), anyString(), anyString());

        assertEquals(ParentAdvance.SKIPPED, chain.advanceParent(ADMIN, "a"));

        verify(transactionManager).rollback(any());
        TaskStatusChange skip = skippedRow(SkipReason.OTHER);
        assertEquals(TaskStatusHistory.SwitchCode.T1, skip.switchCode());
        assertTrue(skip.reason().contains("IllegalStateException"), skip.reason());
    }

    @Test
    void t1IgnoresATaskThatIsNotAParentOrNotAtAStageThatCanGoToTheClient() {
        task(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, null);
        output("a", TaskStatusCatalog.COMPLETED, ReviewPipelineStatus.READY);
        assertEquals(ParentAdvance.NOT_APPLICABLE, chain.advanceParent(ADMIN, "a"));

        task(TaskStatusCatalog.REVIEW_A5, TaskKind.PARENT, null);
        assertEquals(ParentAdvance.NOT_APPLICABLE, chain.advanceParent(ADMIN, "a"), "already with the client (R8)");
        verify(taskRepository, never()).casSendToClient(anyString(), anyString(), anyString(), any(), any(), anyInt());
    }
}
