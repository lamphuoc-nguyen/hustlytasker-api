package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.AddReactionRequest;
import xyz.hustlytasker.review.dto.request.CreateCommentRequest;
import xyz.hustlytasker.review.dto.request.CreateGuestCommentRequest;
import xyz.hustlytasker.review.dto.request.EditCommentRequest;
import xyz.hustlytasker.review.dto.request.InitiateCommentAttachmentRequest;
import xyz.hustlytasker.review.dto.request.InitiateGuestCommentAttachmentRequest;
import xyz.hustlytasker.review.dto.response.CommentDeleteResponse;
import xyz.hustlytasker.review.dto.response.CommentReactionResponse;
import xyz.hustlytasker.review.dto.response.CommentResponse;
import xyz.hustlytasker.review.dto.response.InitiateCommentAttachmentResponse;

import java.util.List;

/**
 * F07 C1c — comment theo timecode (sequence #1-13) — cộng nhánh KHÁCH của F08 C1 (sequence #17-27), và từ RV Giai đoạn D/E
 * toàn bộ vòng đời comment ở cả hai phía (sửa, xoá, reaction, ảnh đính kèm — class F07 {@code CommentsService}).
 *
 * <p>Một service cho cả hai phía là quyết định của checklist F08 §5, không phải tiện tay: bảng
 * {@code ReviewComment} có một constraint {@code comment_author_xor} mà CẢ HAI nhánh phải thoả, và
 * {@code commentCount} mà cả hai phải tăng. Hai service song song nghĩa là hai bản sao của cùng hai
 * luật đó, tức đúng loại "một luật siết ở một đường, mở ở đường kia" mà §2.5 đếm được sáu lần.
 *
 * <p><b>Mọi method phía khách</b> nhận {@code slug} + hai token thô, không nhận {@code ShareLink}/{@code GuestSession} đã
 * giải sẵn — cổng và danh tính là phần không thể bỏ, xem {@code GuestWriteContextResolver}.
 */
public interface ReviewCommentService {

    // ================================================================================ nhân viên

    List<CommentResponse> listComments(String userId, String versionId);

    /**
     * Comment của KHÁCH ({@code internal=false}) trên một version, nhìn từ phía nhân viên — cũ nhất trước như {@code /r/}.
     * Cùng guard đọc với {@link #listComments}. Là danh sách RIÊNG, không gộp vào {@code listComments}: ranh giới
     * {@code isInternal} được chốt giữ nguyên (RV 2026-09-10), trang review nhân viên chỉ cần đọc được mặt kia của nó.
     */
    List<CommentResponse> listClientComments(String userId, String versionId);

    /** F07 msg#8-13. RV D3: msg#11 (phải có body/annotation/ảnh; mốc thời gian trong độ dài video) + RV-4 (cha hợp lệ). */
    CommentResponse createComment(String userId, String versionId, CreateCommentRequest request);

    /**
     * RV C4 (class F07 {@code CommentsService.setResolved}). Mọi thành viên workspace của version; chỉ comment gốc.
     * {@code Q-RV-7}: đã resolve thì no-op, giữ người/giờ đầu tiên.
     */
    CommentResponse resolveComment(String userId, String commentId);

    /** RV C4 — mở lại. Chưa resolve thì no-op. */
    CommentResponse reopenComment(String userId, String commentId);

    /** RV D4 — chỉ tác giả (1301). Chỉ đổi chữ; đặt {@code editedAt}. */
    CommentResponse editComment(String userId, String commentId, EditCommentRequest request);

    /** RV D4 — tác giả hoặc admin (1302). Xoá mềm gốc + reply còn sống; {@code commentCount} trừ đúng số dòng đổi. */
    CommentDeleteResponse deleteComment(String userId, String commentId);

    /** RV D5 (class F07 {@code addReaction}) — bấm lại cùng emoji là no-op. Trả reaction gộp của comment. */
    List<CommentReactionResponse> addReaction(String userId, String commentId, AddReactionRequest request);

    /** RV D5 — gỡ reaction của chính mình; không có thì trả nguyên trạng. */
    List<CommentReactionResponse> removeReaction(String userId, String commentId, String emoji);

    /** RV D6 — vé PUT R2 cho một ảnh đính kèm; thành viên workspace ACTIVE, gói cho ghi, ảnh ≤ 10MB. */
    InitiateCommentAttachmentResponse initiateAttachment(String userId, InitiateCommentAttachmentRequest request);

    /** RV D6 — URL GET ký ngắn hạn cho {@code /raw}; quyền kiểm lại qua comment → version → workspace. */
    String resolveAttachmentRawUrl(String userId, String attachmentId);

    // ================================================================================ khách (/r/)

    /** F08 C1 (msg#18-27) — khách bình luận qua {@code /r/[slug]}. RV D3/E2: cùng luật msg#11 + RV-4 + ảnh đính kèm. */
    CommentResponse createGuestComment(String slug,
                                       String unlockToken,
                                       String guestToken,
                                       CreateGuestCommentRequest request,
                                       String userAgent);

    /**
     * RV E1 ({@code RV-17}) — khách đọc comment công khai của một version trong link, cũ nhất trước. {@code guestToken}
     * tuỳ chọn: có thì {@code mine}/{@code reactedByMe} theo phiên đó. Không kiểm {@code allowComments}: đọc vẫn được khi
     * link tắt bình luận.
     */
    List<CommentResponse> listGuestComments(String slug, String unlockToken, String guestToken, String versionId);

    /** RV E2 — khách sửa comment của chính phiên mình (khác phiên ⇒ 1304). */
    CommentResponse editGuestComment(String slug, String unlockToken, String guestToken, String commentId,
                                     EditCommentRequest request);

    /** RV E2 — khách xoá comment của chính phiên mình; gốc kéo theo reply còn sống như D4. */
    CommentDeleteResponse deleteGuestComment(String slug, String unlockToken, String guestToken, String commentId);

    /**
     * Velox client review — the client's side marks one of ITS threads done (or reopens it). Any guest on the link may,
     * not only the author: a client team shares its feedback. Team threads stay the team's to close (1304). Roots only.
     */
    CommentResponse setGuestThreadResolved(String slug, String unlockToken, String guestToken, String commentId,
                                           boolean resolved);

    /** RV E2 — reaction của khách trên comment công khai; cần phiên có sẵn ({@code X-Guest-Token}) ⇒ thiếu 1163. */
    List<CommentReactionResponse> addGuestReaction(String slug, String unlockToken, String guestToken, String commentId,
                                                   AddReactionRequest request);

    List<CommentReactionResponse> removeGuestReaction(String slug, String unlockToken, String guestToken, String commentId,
                                                      String emoji);

    /** RV E2 — vé PUT R2 cho ảnh đính kèm của khách; cần phiên có sẵn, link phải cho bình luận. */
    InitiateCommentAttachmentResponse initiateGuestAttachment(String slug, String unlockToken, String guestToken,
                                                              InitiateGuestCommentAttachmentRequest request);

    /** RV E2 — {@code /raw} phía khách: ảnh của comment công khai trong link ⇒ GET ký ngắn hạn; nội bộ/không có ⇒ 1164. */
    String resolveGuestAttachmentRawUrl(String slug, String unlockToken, String attachmentId);
}
