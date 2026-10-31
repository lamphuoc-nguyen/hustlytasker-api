package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.portal.dto.request.CreateTaskCommentRequest;
import xyz.hustlytasker.portal.dto.request.EditTaskCommentRequest;
import xyz.hustlytasker.portal.dto.response.MentionTargetResponse;
import xyz.hustlytasker.portal.dto.response.StaffCommentResponse;
import xyz.hustlytasker.portal.dto.response.TaskActivityEventResponse;
import xyz.hustlytasker.portal.dto.response.TaskFeedItemResponse;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.entity.CommentVisibility;
import xyz.hustlytasker.portal.entity.TaskComment;
import xyz.hustlytasker.portal.entity.TaskCommentReaction;
import xyz.hustlytasker.portal.entity.TaskCommentReadState;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.portal.repository.TaskCommentReactionRepository;
import xyz.hustlytasker.portal.repository.TaskCommentReadStateRepository;
import xyz.hustlytasker.portal.repository.TaskCommentRepository;
import xyz.hustlytasker.portal.service.TaskCommentActionsService;
import xyz.hustlytasker.portal.util.PortalTextSanitizer;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * F11 Giai đoạn C. Xem javadoc {@link TaskCommentActionsService} và {@code F11_TASK_COMMENTS_CHECKLIST.md}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskCommentActionsServiceImpl implements TaskCommentActionsService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** {@code auditLog(EVENT_LABELS)} msg#7-8 — targetType dùng để lọc AuditLog thuộc về một Task cụ thể.
     * Chưa có code nào ghi vào bảng này (F11 checklist §1 A1), nên giá trị này chưa được xác nhận bởi
     * dữ liệu thật — chọn tên lớp entity ({@code "Task"}) làm quy ước, sửa lại ngay khi có writer đầu tiên
     * nếu nó dùng tên khác. */
    private static final String AUDIT_TARGET_TYPE_TASK = "Task";

    // \w một mình bỏ sót dấu gạch ngang — username không bị ràng buộc ký tự ở tầng validate (grep
    // không thấy @Pattern nào trên username), nên "@nguyen-van-a" là một handle hợp lệ cần bắt được.
    private static final Pattern MENTION_PATTERN = Pattern.compile("@([\\w.-]+)");

    private final TaskAccessGuard taskAccessGuard;
    private final TaskRepository taskRepository;
    private final TaskCommentRepository commentRepository;
    private final TaskCommentReactionRepository reactionRepository;
    private final TaskCommentReadStateRepository readStateRepository;
    private final AuditLogRepository auditLogRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final RateLimitService rateLimitService;
    private final Clock clock;
    private final EntitlementsService entitlementsService;
    // UX core-flow D13: the person who handed out an action item is told it was done only while still an active member of
    // the task's folder (the mentions and the "assigned to you" notice already require a member row).
    private final xyz.hustlytasker.task.util.TaskPeople taskPeople;
    // Start gate (V107): a task's comments and activity are its content — closed to its assigned editor until Start while
    // the workspace requires it (403 / 1550), and its unread count is left out of their counts.
    private final xyz.hustlytasker.task.util.StartGate startGate;

    @Override
    @Transactional(readOnly = true)
    public List<TaskFeedItemResponse> getTaskActivityFeed(String userId, String taskId) {
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, taskId);

        List<TaskComment> comments = commentRepository.findByTaskIdAndDeletedFalseOrderByCreatedAtAsc(taskId);
        Map<String, Map<String, Long>> reactionsByComment = aggregateReactions(comments);
        List<TaskFeedItemResponse> items = comments.stream()
                .map(c -> TaskFeedItemResponse.ofComment(
                        StaffCommentResponse.fromEntity(c, reactionsByComment.getOrDefault(c.getId(), Map.of()))))
                .collect(Collectors.toCollection(java.util.ArrayList::new));

        // ⚠️ P7 F2 (2026-09-03) — câu này LUÔN trả về rỗng, và đó là giới hạn ĐÃ BIẾT chứ không phải bug.
        // Không điểm ghi audit nào trong 15 điểm hiện có dùng targetType = "Task"; tám giá trị đang được
        // ghi là BillingProfile/BonusConfig/Client/ClientShareLink/Payment/Payroll/PayrollLock/Workspace.
        // Chủ dự án đã chốt GIỮ NGUYÊN: thêm writer "Task" là thêm dữ liệu người dùng thấy trên feed,
        // thuộc loại §1.1 phải có quyết định sản phẩm. Xem HISTORY_CODE_REVIEWS §13.1 (P7-1).
        List<AuditLog> events = auditLogRepository.findByWorkspaceIdAndTargetTypeAndTargetIdOrderByCreatedAtAsc(
                ctx.task().getWorkspaceId(), AUDIT_TARGET_TYPE_TASK, taskId);
        events.stream()
                .map(e -> TaskFeedItemResponse.ofEvent(TaskActivityEventResponse.fromEntity(e)))
                .forEach(items::add);

        return items.stream()
                .sorted(Comparator.comparing(TaskFeedItemResponse::createdAt))
                .toList();
    }

    @Override
    @Transactional
    public StaffCommentResponse create(String userId, String taskId, CreateTaskCommentRequest request) {
        checkRateLimit(userId);
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, taskId);
        // AF A2.3 (OPEN_ITEMS N44 (3)): comment task phía nhân viên (tạo/sửa/xoá/reaction/giao/đóng/mở) là đường GHI chưa
        // qua khoá ghi theo gói — comment review (ReviewCommentServiceImpl) đã gate từ F17 F, còn đây thì chưa.
        entitlementsService.assertWriteAllowed(taskAccessGuard.loadActiveWorkspace(ctx.task().getWorkspaceId()).getProfileId());

        String body = PortalTextSanitizer.sanitizeClientText(request.getBody());
        if (body == null) {
            throw new AppException(ErrorCode.PORTAL_COMMENT_BODY_REQUIRED);
        }

        if (request.getParentId() != null) {
            commentRepository.findById(request.getParentId())
                    .filter(p -> !p.isDeleted() && p.getTaskId().equals(taskId))
                    .orElseThrow(() -> new AppException(ErrorCode.PORTAL_TASK_COMMENT_PARENT_INVALID));
        }

        TaskComment comment = commentRepository.saveAndFlush(TaskComment.builder()
                .taskId(taskId)
                .authorType("STAFF")
                .authorUserId(userId)
                .visibility(request.getVisibility())
                .body(body)
                .deleted(false)
                .createdAt(LocalDateTime.now(clock))
                .parentId(request.getParentId())
                .build());

        notifyMentions(ctx.task(), comment, userId, body);

        AUDIT_LOG.info("event=TASK_COMMENT_ADDED taskId={} commentId={} userId={} visibility={}",
                taskId, comment.getId(), userId, comment.getVisibility());
        return StaffCommentResponse.fromEntity(comment, Map.of());
    }

    @Override
    @Transactional
    public StaffCommentResponse edit(String userId, String commentId, EditTaskCommentRequest request) {
        checkRateLimit(userId);
        TaskComment comment = loadLiveComment(commentId);
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, comment.getTaskId());
        // AF A2.3 (OPEN_ITEMS N44 (3)): comment task phía nhân viên (tạo/sửa/xoá/reaction/giao/đóng/mở) là đường GHI chưa
        // qua khoá ghi theo gói — comment review (ReviewCommentServiceImpl) đã gate từ F17 F, còn đây thì chưa.
        entitlementsService.assertWriteAllowed(taskAccessGuard.loadActiveWorkspace(ctx.task().getWorkspaceId()).getProfileId());

        if (!userId.equals(comment.getAuthorUserId())) {
            throw new AppException(ErrorCode.TASK_ACCESS_DENIED);
        }

        String body = PortalTextSanitizer.sanitizeClientText(request.getBody());
        if (body == null) {
            throw new AppException(ErrorCode.PORTAL_COMMENT_BODY_REQUIRED);
        }

        comment.setBody(body);
        comment.setEditedAt(LocalDateTime.now(clock));
        commentRepository.saveAndFlush(comment);

        AUDIT_LOG.info("event=TASK_COMMENT_EDITED taskId={} commentId={} userId={}",
                comment.getTaskId(), commentId, userId);
        return StaffCommentResponse.fromEntity(comment, reactionsFor(commentId));
    }

    @Override
    @Transactional
    public void delete(String userId, String commentId) {
        checkRateLimit(userId);
        TaskComment comment = loadLiveComment(commentId);
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, comment.getTaskId());
        // AF A2.3 (OPEN_ITEMS N44 (3)): comment task phía nhân viên (tạo/sửa/xoá/reaction/giao/đóng/mở) là đường GHI chưa
        // qua khoá ghi theo gói — comment review (ReviewCommentServiceImpl) đã gate từ F17 F, còn đây thì chưa.
        entitlementsService.assertWriteAllowed(taskAccessGuard.loadActiveWorkspace(ctx.task().getWorkspaceId()).getProfileId());

        boolean isAuthor = userId.equals(comment.getAuthorUserId());
        if (!isAuthor && !ctx.isAdmin()) {
            throw new AppException(ErrorCode.TASK_ACCESS_DENIED);
        }

        comment.setDeleted(true);
        commentRepository.saveAndFlush(comment);

        AUDIT_LOG.info("event=TASK_COMMENT_DELETED taskId={} commentId={} userId={}",
                comment.getTaskId(), commentId, userId);
    }

    @Override
    @Transactional
    public StaffCommentResponse toggleReaction(String userId, String commentId, String emoji) {
        checkRateLimit(userId);
        TaskComment comment = loadLiveComment(commentId);
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, comment.getTaskId());
        // AF A2.3 (OPEN_ITEMS N44 (3)): comment task phía nhân viên (tạo/sửa/xoá/reaction/giao/đóng/mở) là đường GHI chưa
        // qua khoá ghi theo gói — comment review (ReviewCommentServiceImpl) đã gate từ F17 F, còn đây thì chưa.
        entitlementsService.assertWriteAllowed(taskAccessGuard.loadActiveWorkspace(ctx.task().getWorkspaceId()).getProfileId());

        boolean added = reactionRepository.findByCommentIdAndUserIdAndEmoji(commentId, userId, emoji)
                .map(existing -> {
                    reactionRepository.delete(existing);
                    return false;
                })
                .orElseGet(() -> {
                    reactionRepository.saveAndFlush(TaskCommentReaction.builder()
                            .commentId(commentId)
                            .emoji(emoji)
                            .userId(userId)
                            .viaShareLinkId(null)
                            .createdAt(LocalDateTime.now(clock))
                            .build());
                    return true;
                });

        AUDIT_LOG.info("event=TASK_COMMENT_REACTED taskId={} commentId={} userId={} emoji={} added={}",
                comment.getTaskId(), commentId, userId, emoji, added);
        return StaffCommentResponse.fromEntity(comment, reactionsFor(commentId));
    }

    @Override
    @Transactional
    public StaffCommentResponse assign(String userId, String commentId, String assigneeUserId) {
        checkRateLimit(userId);
        TaskComment comment = loadLiveComment(commentId);
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, comment.getTaskId());
        // AF A2.3 (OPEN_ITEMS N44 (3)): comment task phía nhân viên (tạo/sửa/xoá/reaction/giao/đóng/mở) là đường GHI chưa
        // qua khoá ghi theo gói — comment review (ReviewCommentServiceImpl) đã gate từ F17 F, còn đây thì chưa.
        entitlementsService.assertWriteAllowed(taskAccessGuard.loadActiveWorkspace(ctx.task().getWorkspaceId()).getProfileId());

        if (assigneeUserId == null) {
            // Hai cạnh "bỏ giao việc" ở §4 gộp làm một: xoá cả nhóm resolve luôn an toàn ngay cả khi
            // xuất phát từ trạng thái "mở" (resolve vốn đã null sẵn, ghi đè null lên null là vô hại).
            comment.setActionAssignedAt(null);
            comment.setActionAssignedById(null);
            comment.setActionAssignedToId(null);
            comment.setActionResolvedAt(null);
            comment.setActionResolvedById(null);
        } else {
            boolean assigneeInWorkspace = workspaceMemberRepository
                    .existsByUserIdAndWorkspaceId(assigneeUserId, ctx.task().getWorkspaceId());
            if (!assigneeInWorkspace) {
                throw new AppException(ErrorCode.PORTAL_TASK_COMMENT_ASSIGNEE_INVALID);
            }
            comment.setActionAssignedAt(LocalDateTime.now(clock));
            comment.setActionAssignedById(userId);
            comment.setActionAssignedToId(assigneeUserId);
        }
        commentRepository.saveAndFlush(comment);

        if (assigneeUserId != null) {
            notifyUser(assigneeUserId, NotificationType.COMMENT_ASSIGNED, userId, comment,
                    "Bạn được giao một action item",
                    displayName(userId) + " đã giao cho bạn một action item trong bình luận của task.");
        }

        AUDIT_LOG.info("event=TASK_COMMENT_ASSIGNED taskId={} commentId={} userId={} assigneeUserId={}",
                comment.getTaskId(), commentId, userId, assigneeUserId);
        return StaffCommentResponse.fromEntity(comment, reactionsFor(commentId));
    }

    @Override
    @Transactional
    public StaffCommentResponse resolve(String userId, String commentId) {
        checkRateLimit(userId);
        TaskComment comment = loadLiveComment(commentId);
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, comment.getTaskId());
        // AF A2.3 (OPEN_ITEMS N44 (3)): comment task phía nhân viên (tạo/sửa/xoá/reaction/giao/đóng/mở) là đường GHI chưa
        // qua khoá ghi theo gói — comment review (ReviewCommentServiceImpl) đã gate từ F17 F, còn đây thì chưa.
        entitlementsService.assertWriteAllowed(taskAccessGuard.loadActiveWorkspace(ctx.task().getWorkspaceId()).getProfileId());

        if (comment.getActionAssignedToId() == null) {
            throw new AppException(ErrorCode.PORTAL_TASK_COMMENT_ACTION_NOT_OPEN);
        }

        comment.setActionResolvedAt(LocalDateTime.now(clock));
        comment.setActionResolvedById(userId);
        commentRepository.saveAndFlush(comment);

        if (comment.getActionAssignedById() != null && !comment.getActionAssignedById().equals(userId)
                && (taskPeople == null || taskPeople.isActiveMember(comment.getActionAssignedById(), ctx.task().getWorkspaceId()))) {
            notifyUser(comment.getActionAssignedById(), NotificationType.COMMENT_RESOLVED, userId, comment,
                    "Một action item bạn giao đã được xử lý",
                    displayName(userId) + " đã đánh dấu hoàn thành một action item bạn từng giao.");
        }

        AUDIT_LOG.info("event=TASK_COMMENT_RESOLVED taskId={} commentId={} userId={}",
                comment.getTaskId(), commentId, userId);
        return StaffCommentResponse.fromEntity(comment, reactionsFor(commentId));
    }

    @Override
    @Transactional
    public StaffCommentResponse reopen(String userId, String commentId) {
        checkRateLimit(userId);
        TaskComment comment = loadLiveComment(commentId);
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, comment.getTaskId());
        // AF A2.3 (OPEN_ITEMS N44 (3)): comment task phía nhân viên (tạo/sửa/xoá/reaction/giao/đóng/mở) là đường GHI chưa
        // qua khoá ghi theo gói — comment review (ReviewCommentServiceImpl) đã gate từ F17 F, còn đây thì chưa.
        entitlementsService.assertWriteAllowed(taskAccessGuard.loadActiveWorkspace(ctx.task().getWorkspaceId()).getProfileId());

        if (comment.getActionResolvedAt() == null) {
            throw new AppException(ErrorCode.PORTAL_TASK_COMMENT_ACTION_NOT_RESOLVED);
        }

        comment.setActionResolvedAt(null);
        comment.setActionResolvedById(null);
        commentRepository.saveAndFlush(comment);

        AUDIT_LOG.info("event=TASK_COMMENT_REOPENED taskId={} commentId={} userId={}",
                comment.getTaskId(), commentId, userId);
        return StaffCommentResponse.fromEntity(comment, reactionsFor(commentId));
    }

    @Override
    @Transactional
    public void markRead(String userId, String taskId) {
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, taskId);
        // markRead: sổ "đã đọc" của chính người dùng — không gate theo gói (cùng lý lẽ user settings ở bảng rule × path).
        taskAccessGuard.loadActiveWorkspace(ctx.task().getWorkspaceId());

        TaskCommentReadState state = readStateRepository.findByUserIdAndTaskId(userId, taskId)
                .orElseGet(() -> TaskCommentReadState.builder().userId(userId).taskId(taskId).build());
        state.setLastReadAt(LocalDateTime.now(clock));
        readStateRepository.saveAndFlush(state);
    }

    private List<Task> visibleToMember(List<Task> tasks, String userId, WorkspaceMember member, String workspaceId) {
        boolean marketplaceOpen = TaskAccessGuard.isMarketplaceOpen(workspaceMemberRepository, workspaceId);
        return tasks.stream().filter(t -> TaskAccessGuard.isVisibleToMember(t, userId, member, () -> marketplaceOpen)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> unreadCounts(String userId, String workspaceId, List<String> taskIds) {
        // Đọc, không ghi — không gác bằng loadActiveWorkspace, cùng lý luận F08 F6/F10 lst-unr: chặn
        // ĐỌC trên một workspace soft-delete chỉ tước mất khả năng xem lại thứ sắp được khôi phục, không
        // bảo vệ được gì. Chỉ cần xác nhận caller còn là thành viên.
        var member = workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));

        // taskIds do caller truyền vào có thể chứa task ngoài workspace này — lọc lại theo roster
        // task THẬT của workspace thay vì tin nguyên văn danh sách caller gửi lên (cùng kỷ luật IDOR
        // mọi nơi khác trong dự án áp dụng: không tin tham số caller tự khai). Editor scope: an editor's roster is
        // their own tasks.
        // Only the asked tasks are read: this runs for every 100 rows of a list, and a folder can hold thousands.
        List<Task> asked = taskRepository.findAllById(taskIds).stream()
                .filter(t -> workspaceId.equals(t.getWorkspaceId()))
                .toList();
        List<Task> roster = TaskAccessGuard.isAdmin(member.getRole()) ? asked : visibleToMember(asked, userId, member, workspaceId);
        // Start gate: the caller's own not-started tasks (while the workspace requires Start) report no count at all.
        Set<String> locked = startGate.lockedIds(userId, member.getRole(),
                roster.stream().filter(t -> taskIds.contains(t.getId())).toList());
        Set<String> validTaskIds = roster.stream()
                .map(Task::getId)
                .filter(taskIds::contains)
                .filter(id -> !locked.contains(id))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (validTaskIds.isEmpty()) {
            return Map.of();
        }

        Map<String, Long> counts = commentRepository.countUnreadByTaskIds(userId, validTaskIds).stream()
                .collect(Collectors.toMap(TaskCommentRepository.TaskUnreadCount::getTaskId,
                        TaskCommentRepository.TaskUnreadCount::getUnreadCount));
        return validTaskIds.stream()
                .collect(Collectors.toMap(Function.identity(), id -> counts.getOrDefault(id, 0L)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<MentionTargetResponse> mentionTargets(String userId, String taskId, String q) {
        TaskAccessGuard.TaskContext ctx = loadOpenTask(userId, taskId);
        String query = q == null ? "" : q;
        return workspaceMemberRepository.searchMentionableMembers(ctx.task().getWorkspaceId(), query, UserRole.CLIENT).stream()
                .map(MentionTargetResponse::fromProjection)
                .toList();
    }

    /** The task guard at MEMBER (IDOR-generic, editor scope), then the Start gate: every comment path of a task. */
    private TaskAccessGuard.TaskContext loadOpenTask(String userId, String taskId) {
        TaskAccessGuard.TaskContext ctx = taskAccessGuard.loadTaskForCaller(userId, taskId, WorkspaceRole.MEMBER);
        startGate.requireOpen(ctx, userId);
        return ctx;
    }

    private void checkRateLimit(String userId) {
        if (!rateLimitService.isTaskCommentActionAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }

    private TaskComment loadLiveComment(String commentId) {
        return commentRepository.findById(commentId)
                .filter(c -> !c.isDeleted())
                .orElseThrow(() -> new AppException(ErrorCode.PORTAL_TASK_COMMENT_NOT_FOUND));
    }

    private Map<String, Map<String, Long>> aggregateReactions(List<TaskComment> comments) {
        if (comments.isEmpty()) {
            return Map.of();
        }
        return reactionRepository.findByCommentIdIn(comments.stream().map(TaskComment::getId).toList()).stream()
                .collect(Collectors.groupingBy(TaskCommentReaction::getCommentId,
                        Collectors.groupingBy(TaskCommentReaction::getEmoji, Collectors.counting())));
    }

    private Map<String, Long> reactionsFor(String commentId) {
        return reactionRepository.findByCommentIdIn(List.of(commentId)).stream()
                .collect(Collectors.groupingBy(TaskCommentReaction::getEmoji, Collectors.counting()));
    }

    /**
     * msg#18-21: {@code resolveMentions(body, taskId)} + {@code buildTaskMentionUsers(taskId)} +
     * lọc HT-026 — {@code searchMentionableMembers} đã lọc {@code role != CLIENT} ngay trong query
     * nguồn (module {@code tenant}), nên ở đây chỉ còn việc khớp {@code @handle} với {@code username}.
     * Mentions không được lưu (A2) — chỉ dùng để tính danh sách người nhận thông báo.
     *
     * <p><b>Chỉ chạy khi {@code visibility = INTERNAL}</b> — sequence bọc cả msg#20 lẫn msg#21 trong
     * {@code opt [visibility = INTERNAL]} (đã kiểm bằng toạ độ: khối mở ngay sau msg#19, đóng trước
     * msg#22). Một bình luận nhân viên gửi cho KHÁCH không sinh thông báo nội bộ, kể cả khi có
     * {@code @mention}. Nhánh gác này bị bỏ sót ở Giai đoạn C và được bổ sung 2026-08-28 sau khi
     * user chốt Q3 — xem [`HISTORY_CODE_REVIEWS.md`] §11.3 (F11-1). Đổi chiều nó là đổi "ai nhận
     * thông báo", thứ §1.1 của PROJECT_STATE cấm làm mà không có quyết định tường minh; hai test
     * {@code mentionInInternalCommentNotifies} / {@code mentionInClientVisibleCommentDoesNotNotify}
     * ghim cả hai chiều.
     */
    private void notifyMentions(Task task, TaskComment comment, String actorId, String body) {
        if (comment.getVisibility() != CommentVisibility.INTERNAL) {
            return;
        }

        Set<String> handles = new LinkedHashSet<>();
        Matcher matcher = MENTION_PATTERN.matcher(body);
        while (matcher.find()) {
            handles.add(matcher.group(1));
        }
        if (handles.isEmpty()) {
            return;
        }

        List<WorkspaceMemberRepository.MentionCandidate> candidates =
                workspaceMemberRepository.searchMentionableMembers(task.getWorkspaceId(), "", UserRole.CLIENT);
        String actorName = displayName(actorId);
        candidates.stream()
                .filter(c -> handles.contains(c.getUsername()))
                .filter(c -> !c.getUserId().equals(actorId))
                .forEach(c -> notifyUser(c.getUserId(), NotificationType.TASK_COMMENT, actorId, comment,
                        "Bạn được nhắc trong một bình luận",
                        actorName + " đã nhắc bạn trong một bình luận trên task \"" + task.getTitle() + "\"."));
    }

    private void notifyUser(String recipientId, NotificationType type, String actorId, TaskComment comment,
                             String title, String body) {
        try {
            notificationRepository.saveAndFlush(Notification.builder()
                    .userId(recipientId)
                    .type(type)
                    .title(title)
                    .body(body)
                    .actorId(actorId)
                    // Without the task id the notification list has nothing to open (BUG-S3B-013).
                    .taskId(comment.getTaskId())
                    .build());
        } catch (Exception e) {
            log.error("F11: không gửi được thông báo {} cho userId={} (commentId={})",
                    type, recipientId, comment.getId(), e);
        }
    }

    private String displayName(String userId) {
        return userRepository.findById(userId)
                .map(u -> (u.getDisplayName() != null && !u.getDisplayName().isBlank())
                        ? u.getDisplayName() : u.getUsername())
                .orElse("Một thành viên");
    }
}
