package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.CreateCommentRequest;
import xyz.hustlytasker.review.dto.request.CreateGuestCommentRequest;
import xyz.hustlytasker.review.dto.response.CommentResponse;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.ReviewCommentService;
import xyz.hustlytasker.review.util.GuestShareVersionResolver;
import xyz.hustlytasker.review.util.GuestWriteContextResolver;
import xyz.hustlytasker.review.util.ReviewAccessGuard;

import java.util.List;

/**
 * F07 C1c (sequence #1-13). Guard IDOR/không-active đi qua {@link ReviewAccessGuard} đúng khuôn F06 —
 * đọc trước rồi verify workspaceId đọc RA từ chính version, không tin thẳng versionId từ URL.
 */
@Service
@RequiredArgsConstructor
public class ReviewCommentServiceImpl implements ReviewCommentService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final ReviewVersionRepository versionRepository;
    private final ReviewCommentRepository commentRepository;
    private final ReviewAccessGuard accessGuard;
    // F17 F: bình luận cố ý miễn phí mọi gói (§2.5), nhưng GRACE/LOCKED vẫn là chỉ-đọc — bảng rule × path hàng "comment".
    // Đường guest (createGuestComment) cố ý KHÔNG gate: khách của khách không có quan hệ gì với gói, và trả BILLING_*
    // cho họ là lộ trạng thái thanh toán của studio ra ngoài.
    private final xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    private final GuestWriteContextResolver guestWriteContextResolver;
    private final GuestShareVersionResolver guestShareVersionResolver;

    @Override
    @Transactional(readOnly = true)
    public List<CommentResponse> listComments(String userId, String versionId) {
        ReviewVersion version = loadVersionForCaller(userId, versionId);
        return commentRepository.findByVersionIdAndInternalTrueAndDeletedAtIsNullOrderByCreatedAtDesc(version.getId())
                .stream()
                .map(CommentResponse::fromEntity)
                .toList();
    }

    @Override
    @Transactional
    public CommentResponse createComment(String userId, String versionId, CreateCommentRequest request) {
        ReviewVersion version = loadVersionForCaller(userId, versionId);
        // F08 F6 (bảng rule × path): ghi thì workspace phải còn ACTIVE. listComments dùng chung
        // loadVersionForCaller nhưng KHÔNG gọi dòng này — đọc lại thứ mình sắp khôi phục là hợp lệ.
        xyz.hustlytasker.tenant.entity.Workspace workspace = accessGuard.requireActiveWorkspace(version.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        // msg#10: comment chỉ neo được vào video đã xử lý xong — timecode/duration của một bản đang
        // encode chưa có ý nghĩa gì để hiển thị. Cùng mã REVIEW_VERSION_NOT_READY của ReviewPlaybackService.
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }

        // msg#11: khớp constraint DB comment_range_needs_timecode — tra trước, đừng để va constraint.
        if (request.getDurationMs() != null && request.getTimecodeMs() == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }

        ReviewComment comment = commentRepository.save(ReviewComment.builder()
                .versionId(version.getId())
                .parentId(request.getParentId())
                .body(request.getBody())
                .timecodeMs(request.getTimecodeMs())
                .durationMs(request.getDurationMs())
                .annotation(request.getAnnotation())
                .internal(true)
                .authorId(userId)
                .build());
        // #12: cùng transaction với insert ở trên — cùng thắng hoặc cùng thua, xem javadoc repository.
        commentRepository.incrementCommentCount(version.getId());

        AUDIT_LOG.info("event=REVIEW_COMMENT_CREATE userId={} workspaceId={} versionId={} commentId={}",
                userId, version.getWorkspaceId(), version.getId(), comment.getId());

        return CommentResponse.fromEntity(comment);
    }

    // ================================================================================ F08 C1

    @Override
    @Transactional
    public CommentResponse createGuestComment(String slug,
                                              String unlockToken,
                                              String guestToken,
                                              CreateGuestCommentRequest request,
                                              String userAgent) {
        GuestWriteContextResolver.GuestWriteContext ctx =
                guestWriteContextResolver.resolve(slug, unlockToken, guestToken, request, userAgent);

        // ShareLink.allowComments = false ⇒ trang /r/ không hiện khung comment, nên POST tới đây là
        // request không phát ra được từ giao diện. Diagram KHÔNG viết bước này ra thành một message
        // (cụm 2 không có nhánh nào cho nó) — nhưng msg#48 thì có, và nó là bằng chứng gián tiếp:
        // ghi chú kèm QUYẾT ĐỊNH được đặc cách "vẫn lưu, chỉ chuyển thành internal khi allowComments
        // = false". Một đặc cách chỉ có nghĩa khi luật gốc là "allowComments=false thì khách không
        // bình luận được". Ghi lại ở đây vì đây là suy luận, không phải câu chữ của diagram.
        if (!ctx.share().isAllowComments()) {
            throw new AppException(ErrorCode.GUEST_COMMENTS_DISABLED);
        }

        GuestShareVersionResolver.ResolvedVersion resolved =
                guestShareVersionResolver.resolve(ctx.share(), request.getVersionId());
        ReviewVersion version = resolved.version();

        // Cùng hai guard của nhánh nhân viên ở trên, cố ý dùng LẠI y nguyên chứ không nới cho khách:
        // lý do của chúng là vật lý (không neo timecode vào một video chưa encode xong) và là
        // constraint DB (comment_range_needs_timecode), cả hai không phân biệt ai đang gõ.
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }
        if (request.getDurationMs() != null && request.getTimecodeMs() == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }

        ReviewComment comment = commentRepository.save(ReviewComment.builder()
                .versionId(version.getId())
                .parentId(request.getParentId())
                .body(request.getBody())
                .timecodeMs(request.getTimecodeMs())
                .durationMs(request.getDurationMs())
                .annotation(request.getAnnotation())
                // Ba dòng dưới là toàn bộ khác biệt về DỮ LIỆU giữa comment khách và comment nhân
                // viên. internal=false: khách thấy được (mặc định của entity là true — nhánh nhân
                // viên). authorId để NGUYÊN null: comment_author_xor cấm cả hai cùng có giá trị.
                .internal(false)
                .guestSessionId(ctx.guest().getId())
                .guestName(ctx.guest().getName())
                .shareLinkId(ctx.share().getId())
                .build());
        commentRepository.incrementCommentCount(version.getId());

        AUDIT_LOG.info("event=REVIEW_GUEST_COMMENT_CREATE shareLinkId={} guestSessionId={} versionId={} commentId={}",
                ctx.share().getId(), ctx.guest().getId(), version.getId(), comment.getId());

        return CommentResponse.fromEntity(comment);
    }

    private ReviewVersion loadVersionForCaller(String userId, String versionId) {
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(versionId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireVersionAccess(userId, version.getWorkspaceId());
        return version;
    }
}
