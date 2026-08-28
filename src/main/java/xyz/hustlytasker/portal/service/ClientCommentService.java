package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.dto.response.PortalCommentResponse;

import java.util.List;

/**
 * F09 C5 — bình luận/reaction cấp {@code Task} trên portal. KHÔNG có trong sequence diagram (§3 "what the
 * sequence does not cover") nhưng có trong class diagram ({@code postCommentViaToken}/
 * {@code toggleReactionViaToken}/{@code getCommentFeedViaToken}) — mọi lỗi ngoài phạm vi vẫn dùng chung
 * {@link xyz.hustlytasker.common.exception.ErrorCode#PORTAL_LINK_UNAVAILABLE} như phần còn lại của module,
 * vì diagram không vẽ ra một thông báo riêng nào để theo.
 */
public interface ClientCommentService {

    /** Chỉ trả bình luận {@code visibility=CLIENT} — xem javadoc {@code TaskCommentRepository}. */
    List<PortalCommentResponse> listComments(ShareLinkScope scope, String taskId);

    /** Luôn ghi {@code authorType=CLIENT}, {@code viaShareLinkId=scope.shareLinkId()}, {@code visibility=CLIENT}. */
    PortalCommentResponse postComment(ShareLinkScope scope, String taskId, String rawBody, String parentId);

    /** Toggle: đã thả thì gỡ, chưa thả thì thêm. */
    void toggleReaction(ShareLinkScope scope, String commentId, String emoji);
}
