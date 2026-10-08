package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.dto.request.CreateTaskCommentRequest;
import xyz.hustlytasker.portal.dto.request.EditTaskCommentRequest;
import xyz.hustlytasker.portal.dto.response.MentionTargetResponse;
import xyz.hustlytasker.portal.dto.response.StaffCommentResponse;
import xyz.hustlytasker.portal.dto.response.TaskFeedItemResponse;

import java.util.List;
import java.util.Map;

/**
 * F11 Giai đoạn C — {@code TaskCommentActions} của class diagram (cluster 1 của sequence, msg 1-24).
 * Nửa NHÂN VIÊN của tính năng bình luận cấp Task mà F09 chỉ build nửa KHÁCH HÀNG ({@link ClientCommentService}).
 * Xem {@code F11_TASK_COMMENTS_CHECKLIST.md} cho toàn bộ quyết định đứng sau các method dưới đây.
 */
public interface TaskCommentActionsService {

    List<TaskFeedItemResponse> getTaskActivityFeed(String userId, String taskId);

    StaffCommentResponse create(String userId, String taskId, CreateTaskCommentRequest request);

    /**
     * BG7 E (D-BG7-11 (5)) — bình luận NỘI BỘ, cho tool {@code add_comment} của MCP: phạm vi cố định {@code INTERNAL} ngay trong
     * service, để chữ khách viết không lái được AI nhắn ra cổng khách. Mọi luật khác của {@link #create} giữ nguyên.
     */
    default StaffCommentResponse createInternal(String userId, String taskId, String body, String parentId) {
        return create(userId, taskId, CreateTaskCommentRequest.builder()
                .body(body).visibility(xyz.hustlytasker.portal.entity.CommentVisibility.INTERNAL).parentId(parentId).build());
    }

    StaffCommentResponse edit(String userId, String commentId, EditTaskCommentRequest request);

    void delete(String userId, String commentId);

    StaffCommentResponse toggleReaction(String userId, String commentId, String emoji);

    StaffCommentResponse assign(String userId, String commentId, String assigneeUserId);

    StaffCommentResponse resolve(String userId, String commentId);

    StaffCommentResponse reopen(String userId, String commentId);

    void markRead(String userId, String taskId);

    Map<String, Long> unreadCounts(String userId, String workspaceId, List<String> taskIds);

    List<MentionTargetResponse> mentionTargets(String userId, String taskId, String q);
}
