package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.CreateCommentRequest;
import xyz.hustlytasker.review.dto.request.CreateGuestCommentRequest;
import xyz.hustlytasker.review.dto.response.CommentResponse;

import java.util.List;

/**
 * F07 C1c — comment theo timecode (sequence #1-13) — cộng nhánh KHÁCH của F08 C1 (sequence #17-27).
 *
 * <p>Một service cho cả hai phía là quyết định của checklist F08 §5, không phải tiện tay: bảng
 * {@code ReviewComment} có một constraint {@code comment_author_xor} mà CẢ HAI nhánh phải thoả, và
 * {@code commentCount} mà cả hai phải tăng. Hai service song song nghĩa là hai bản sao của cùng hai
 * luật đó, tức đúng loại "một luật siết ở một đường, mở ở đường kia" mà §2.5 đếm được sáu lần.
 */
public interface ReviewCommentService {

    List<CommentResponse> listComments(String userId, String versionId);

    CommentResponse createComment(String userId, String versionId, CreateCommentRequest request);

    /**
     * F08 C1 (msg#18-27) — khách bình luận qua {@code /r/[slug]}.
     *
     * <p>Nhận {@code slug} + hai token thô chứ không nhận {@code ShareLink}/{@code GuestSession} đã
     * giải sẵn: cổng và danh tính là một phần KHÔNG THỂ BỎ của thao tác này, và để controller tự lo
     * chúng là mở đường cho một controller tương lai quên mất một nửa. Xem
     * {@code GuestWriteContextResolver} để biết vì sao thứ tự hai bước đó quan trọng.
     */
    CommentResponse createGuestComment(String slug,
                                       String unlockToken,
                                       String guestToken,
                                       CreateGuestCommentRequest request,
                                       String userAgent);
}
