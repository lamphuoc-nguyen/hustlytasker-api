package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.AddReactionRequest;
import xyz.hustlytasker.review.dto.request.CommentAttachmentInput;
import xyz.hustlytasker.review.dto.request.CreateCommentRequest;
import xyz.hustlytasker.review.dto.request.CreateGuestCommentRequest;
import xyz.hustlytasker.review.dto.request.EditCommentRequest;
import xyz.hustlytasker.review.dto.request.InitiateCommentAttachmentRequest;
import xyz.hustlytasker.review.dto.request.InitiateGuestCommentAttachmentRequest;
import xyz.hustlytasker.review.dto.response.CommentAttachmentResponse;
import xyz.hustlytasker.review.dto.response.CommentDeleteResponse;
import xyz.hustlytasker.review.dto.response.CommentReactionResponse;
import xyz.hustlytasker.review.dto.response.CommentResponse;
import xyz.hustlytasker.review.dto.response.InitiateCommentAttachmentResponse;
import xyz.hustlytasker.review.entity.CommentAttachment;
import xyz.hustlytasker.review.entity.CommentReaction;
import xyz.hustlytasker.clientchannel.api.ClientRecipientDirectory;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.CommentAttachmentRepository;
import xyz.hustlytasker.review.repository.CommentReactionRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.GuestSessionService;
import xyz.hustlytasker.review.service.GuestShareGateService;
import xyz.hustlytasker.review.service.ReviewCommentService;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.review.storage.ReviewMediaTypes;
import xyz.hustlytasker.review.util.GuestShareVersionResolver;
import xyz.hustlytasker.review.util.GuestWriteContextResolver;
import xyz.hustlytasker.review.util.MagicByteSniffer;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import xyz.hustlytasker.billing.service.QuotaService;

/**
 * F07 C1c (sequence #1-13) + F08 C1 (khách) + RV C4 (resolve) + RV D (nhân viên: sửa/xoá/reaction/ảnh) + RV E (khách: đọc,
 * sửa/xoá của mình, reaction, ảnh). Guard IDOR/không-active đi qua {@link ReviewAccessGuard} đúng khuôn F06 — đọc trước rồi
 * verify workspaceId đọc RA từ chính version, không tin thẳng versionId/commentId từ URL.
 *
 * <p><b>Mọi đường GHI của nhân viên</b> đi qua {@code requireActiveWorkspace} + {@code assertWriteAllowed} (F08 F6, F17 F).
 * <b>Mọi đường của khách</b> đi qua {@code requireShare} (link chết/hết hạn/chưa mở khoá ⇒ lỗi thật) rồi
 * {@link GuestShareVersionResolver}; khách chỉ chạm comment {@code internal=false} — một mã 1164 cho "nội bộ" và "không
 * có". Đường khách cố ý KHÔNG gate gói: khách của khách không có quan hệ gì với gói, trả BILLING_* cho họ là lộ trạng
 * thái thanh toán của studio.
 */
@Service
@RequiredArgsConstructor
public class ReviewCommentServiceImpl implements ReviewCommentService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    static final int MAX_BODY_LENGTH = 5000;
    /** Trần ảnh đính kèm — kiểm ở {@code initiate} (số client khai) VÀ lúc gắn (HEAD R2, số thật). */
    static final long MAX_ATTACHMENT_BYTES = 10L * 1024 * 1024;
    static final int MAX_EMOJI_CODE_POINTS = 16;
    /** Tiền tố key R2 của ảnh đính kèm; janitor D6 liệt kê dưới tiền tố này. */
    static final String ATTACHMENT_KEY_PREFIX = "review-attach/";
    static final String ATTACHMENT_RAW_PATH_PREFIX = "/api/v1/review/comment-attachments/";
    static final String GUEST_ATTACHMENT_RAW_PATH_TEMPLATE = "/api/v1/review/share/%s/comment-attachments/";
    static final String STAFF_REACTOR_PREFIX = "u:";
    static final String GUEST_REACTOR_PREFIX = "g:";
    /** Đoạn "chủ sở hữu" trong key ảnh của khách — không dùng dấu ':' trong key R2. */
    static final String GUEST_KEY_OWNER_PREFIX = "guest-";
    private static final Duration ATTACHMENT_PUT_TTL = Duration.ofHours(1);
    private static final Duration ATTACHMENT_GET_TTL = Duration.ofMinutes(15);
    /** Allowlist ảnh raster — cố ý không có SVG (script) và không có {@code image/*} mở. Khoá → mime chuẩn hoá. */
    private static final Map<String, String> IMAGE_MIME_CANONICAL = Map.of(
            "image/jpeg", "image/jpeg",
            "image/jpg", "image/jpeg",
            "image/pjpeg", "image/jpeg",
            "image/png", "image/png",
            "image/webp", "image/webp",
            "image/gif", "image/gif");
    private static final Pattern UUID_PATTERN =
            Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern UNSAFE_FILE_CHARS = Pattern.compile("[^A-Za-z0-9._-]");

    private final ReviewVersionRepository versionRepository;
    private final ReviewCommentRepository commentRepository;
    private final CommentReactionRepository reactionRepository;
    private final CommentAttachmentRepository attachmentRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final ReviewAccessGuard accessGuard;
    // F17 F: bình luận cố ý miễn phí mọi gói (§2.5), nhưng GRACE/LOCKED vẫn là chỉ-đọc — bảng rule × path hàng "comment".
    private final EntitlementsService entitlementsService;
    private final QuotaService quotaService;
    private final GuestShareGateService guestShareGateService;
    private final GuestSessionService guestSessionService;
    private final ClientRecipientDirectory clientRecipientDirectory;
    private final GuestWriteContextResolver guestWriteContextResolver;
    private final GuestShareVersionResolver guestShareVersionResolver;
    // UX core-flow B3: a client's comment on the task's client link tells the editor and managers (in-app).
    private final xyz.hustlytasker.review.util.GuestCommentNotifier guestCommentNotifier;
    private final RateLimitService rateLimitService;
    private final R2Storage r2Storage;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    /** Serialized size cap for {@code annotation} — see {@link #requireAnnotationSize}. */
    static final int MAX_ANNOTATION_CHARS = 64 * 1024;

    /** Comment sống + version của nó + vai trò của caller trong workspace — kết quả của một lượt kiểm quyền (nhân viên). */
    private record CommentContext(ReviewComment comment, ReviewVersion version, WorkspaceRole callerRole) {
    }

    /** Link + comment công khai sống nằm trong link + phiên khách (có thể null ở đường đọc). */
    private record GuestCommentContext(ShareLink share, ReviewComment comment, ReviewVersion version, GuestSession guest) {
    }

    /**
     * Người đang xem, để tô {@code mine}/{@code reactedByMe}: nhân viên có {@code userId}, khách có các phiên của chính họ,
     * khách ẩn danh (chưa có phiên) không có gì cả.
     */
    private record Viewer(String reactorKey, String userId, Set<String> guestSessionIds, String rawPathPrefix) {
        static Viewer staff(String userId) {
            return new Viewer(STAFF_REACTOR_PREFIX + userId, userId, Set.of(), ATTACHMENT_RAW_PATH_PREFIX);
        }

        static Viewer guest(GuestSession guest, Set<String> ownSessions, String slug) {
            String prefix = String.format(GUEST_ATTACHMENT_RAW_PATH_TEMPLATE, slug);
            return guest == null
                    ? new Viewer(null, null, Set.of(), prefix)
                    : new Viewer(GUEST_REACTOR_PREFIX + guest.getId(), null, ownSessions, prefix);
        }

        boolean owns(ReviewComment c) {
            return (userId != null && userId.equals(c.getAuthorId()))
                    || (c.getGuestSessionId() != null && guestSessionIds.contains(c.getGuestSessionId()));
        }
    }

    private Viewer guestViewer(GuestSession guest, String slug) {
        return Viewer.guest(guest, guest == null ? Set.of() : clientRecipientDirectory.sessionsOfSamePerson(guest.getId()), slug);
    }

    // ================================================================================ F07 C1c

    @Override
    @Transactional(readOnly = true)
    public List<CommentResponse> listComments(String userId, String versionId) {
        ReviewVersion version = loadVersionForCaller(userId, versionId);
        List<ReviewComment> comments = commentRepository
                .findByVersionIdAndInternalTrueAndDeletedAtIsNullOrderByCreatedAtDesc(version.getId());
        return toResponses(comments, Viewer.staff(userId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<CommentResponse> listClientComments(String userId, String versionId) {
        ReviewVersion version = loadVersionForCaller(userId, versionId);
        // Đúng câu truy vấn listGuestComments dùng — nhân viên thấy y hệt những gì khách thấy trên link.
        List<ReviewComment> comments = commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(version.getId());
        return toResponses(comments, Viewer.staff(userId));
    }

    @Override
    @Transactional
    public CommentResponse createComment(String userId, String versionId, CreateCommentRequest request) {
        ReviewVersion version = loadVersionForCaller(userId, versionId);
        // F08 F6 (bảng rule × path): ghi thì workspace phải còn ACTIVE. listComments dùng chung
        // loadVersionForCaller nhưng KHÔNG gọi dòng này — đọc lại thứ mình sắp khôi phục là hợp lệ.
        Workspace workspace = accessGuard.requireActiveWorkspace(version.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        // msg#10: comment chỉ neo được vào video đã xử lý xong — timecode/duration của một bản đang
        // encode chưa có ý nghĩa gì để hiển thị. Cùng mã REVIEW_VERSION_NOT_READY của ReviewPlaybackService.
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }

        // msg#11 — "[Body + annotation + attachment đều rỗng, hoặc startFrame ngoài phạm vi]".
        String body = normalizeBody(request.getBody());
        List<CommentAttachmentInput> attachmentInputs = request.getAttachments() == null ? List.of() : request.getAttachments();
        requireSomething(body, request.getAnnotation(), attachmentInputs);
        validateTimecode(version, request.getTimecodeMs(), request.getDurationMs());
        validatePage(version, request.getPageNumber(), request.getTimecodeMs(), request.getParentId());

        // RV-4 + kế thừa: reply nằm trong luồng của cha, nên hiện ở đâu cha hiện (cha của khách ⇒ reply công khai).
        boolean internal = true;
        if (request.getParentId() != null) {
            internal = requireValidParent(request.getParentId(), version.getId(), false).isInternal();
        }

        // Kiểm ảnh TRƯỚC khi ghi gì: HEAD R2 là gọi mạng, để sau insert thì mỗi lỗi là một rollback vô ích.
        List<CommentAttachment> attachments = claimAttachments(userId, version.getWorkspaceId(), attachmentInputs);

        // saveAndFlush: hàng ảnh đính kèm bên dưới là native INSERT có FK tới comment — comment phải nằm dưới DB trước.
        ReviewComment comment = commentRepository.saveAndFlush(ReviewComment.builder()
                .versionId(version.getId())
                .parentId(request.getParentId())
                .body(body)
                .timecodeMs(request.getTimecodeMs())
                .durationMs(request.getDurationMs())
                .pageNumber(request.getPageNumber())
                .annotation(request.getAnnotation())
                .internal(internal)
                .authorId(userId)
                .build());
        attachClaimed(comment, attachments);
        // #12: cùng transaction với insert ở trên — cùng thắng hoặc cùng thua, xem javadoc repository.
        commentRepository.incrementCommentCount(version.getId());

        AUDIT_LOG.info("event=REVIEW_COMMENT_CREATE userId={} workspaceId={} versionId={} commentId={} attachments={} reply={}",
                userId, version.getWorkspaceId(), version.getId(), comment.getId(), attachments.size(),
                request.getParentId() != null);

        return CommentResponse.fromEntity(comment, toAttachmentResponses(attachments, ATTACHMENT_RAW_PATH_PREFIX), List.of(), true);
    }

    // ================================================================================ RV C4

    @Override
    @Transactional
    public CommentResponse resolveComment(String userId, String commentId) {
        CommentContext ctx = loadCommentForWrite(userId, commentId);
        if (ctx.comment().getParentId() != null) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_REPLY_NOT_RESOLVABLE);
        }
        int updated = commentRepository.resolveRootIfOpen(commentId, LocalDateTime.now(clock), userId);
        if (updated == 1) {
            AUDIT_LOG.info("event=REVIEW_COMMENT_RESOLVE userId={} workspaceId={} commentId={}",
                    userId, ctx.version().getWorkspaceId(), commentId);
        }
        return reload(commentId, Viewer.staff(userId));
    }

    @Override
    @Transactional
    public CommentResponse reopenComment(String userId, String commentId) {
        CommentContext ctx = loadCommentForWrite(userId, commentId);
        if (ctx.comment().getParentId() != null) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_REPLY_NOT_RESOLVABLE);
        }
        int updated = commentRepository.reopenRootIfResolved(commentId);
        if (updated == 1) {
            AUDIT_LOG.info("event=REVIEW_COMMENT_REOPEN userId={} workspaceId={} commentId={}",
                    userId, ctx.version().getWorkspaceId(), commentId);
        }
        return reload(commentId, Viewer.staff(userId));
    }

    // ================================================================================ RV D4

    @Override
    @Transactional
    public CommentResponse editComment(String userId, String commentId, EditCommentRequest request) {
        CommentContext ctx = loadCommentForWrite(userId, commentId);
        // Comment của khách có authorId null ⇒ không nhân viên nào sửa được chữ của khách.
        if (!userId.equals(ctx.comment().getAuthorId())) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_NOT_AUTHOR);
        }
        applyEdit(ctx.comment(), request);
        AUDIT_LOG.info("event=REVIEW_COMMENT_EDIT userId={} workspaceId={} commentId={}",
                userId, ctx.version().getWorkspaceId(), commentId);
        return reload(commentId, Viewer.staff(userId));
    }

    @Override
    @Transactional
    public CommentDeleteResponse deleteComment(String userId, String commentId) {
        CommentContext ctx = loadCommentForWrite(userId, commentId);
        boolean author = userId.equals(ctx.comment().getAuthorId());
        if (!author && !TaskAccessGuard.isAdmin(ctx.callerRole())) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_DELETE_FORBIDDEN);
        }
        int removed = softDeleteTree(ctx.comment(), ctx.version());
        AUDIT_LOG.info("event=REVIEW_COMMENT_DELETE userId={} workspaceId={} commentId={} removed={} byAdmin={}",
                userId, ctx.version().getWorkspaceId(), commentId, removed, !author);
        return CommentDeleteResponse.builder().id(commentId).removed(removed).build();
    }

    // ================================================================================ RV D5

    @Override
    @Transactional
    public List<CommentReactionResponse> addReaction(String userId, String commentId, AddReactionRequest request) {
        CommentContext ctx = loadCommentForWrite(userId, commentId);
        String emoji = requireEmoji(request.getEmoji());
        int inserted = reactionRepository.insertIfAbsent(UUID.randomUUID().toString(), commentId, emoji,
                userId, null, STAFF_REACTOR_PREFIX + userId);
        if (inserted == 1) {
            AUDIT_LOG.info("event=REVIEW_COMMENT_REACT userId={} workspaceId={} commentId={}",
                    userId, ctx.version().getWorkspaceId(), commentId);
        }
        return reactionsOf(commentId, STAFF_REACTOR_PREFIX + userId);
    }

    @Override
    @Transactional
    public List<CommentReactionResponse> removeReaction(String userId, String commentId, String emoji) {
        loadCommentForWrite(userId, commentId);
        reactionRepository.deleteOwn(commentId, STAFF_REACTOR_PREFIX + userId, emoji.trim());
        return reactionsOf(commentId, STAFF_REACTOR_PREFIX + userId);
    }

    // ================================================================================ RV D6

    @Override
    @Transactional(readOnly = true)
    public InitiateCommentAttachmentResponse initiateAttachment(String userId, InitiateCommentAttachmentRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(userId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        // AF A1.8 (N29 = (a)): ảnh đính kèm cũng là byte trên R2 của gói — cùng cổng trần với initiateUpload (số khai; claim kiểm lại số thật).
        // N82: chỉ kiểm sơ bộ, không khoá — initiate không ghi dòng nào; khoá trần nằm ở claim, nơi ảnh thật được gắn.
        quotaService.checkCanStore(workspace.getProfileId(), request.getSizeBytes());
        if (!rateLimitService.isCommentAttachmentInitiateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        InitiateCommentAttachmentResponse response = presignAttachment(
                workspace.getId(), userId, request.getFileName(), request.getMimeType(), request.getSizeBytes());
        AUDIT_LOG.info("event=REVIEW_COMMENT_ATTACHMENT_INITIATE userId={} workspaceId={} attachmentId={}",
                userId, workspace.getId(), response.getAttachmentId());
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public String resolveAttachmentRawUrl(String userId, String attachmentId) {
        // Một mã cho mọi nhánh "không có / không phải của bạn": ảnh không tồn tại, comment đã xoá, version đã xoá, không
        // phải thành viên — attachmentId đến thẳng từ URL nên không lộ nhánh nào.
        CommentAttachment attachment = attachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        ReviewComment comment = commentRepository.findByIdAndDeletedAtIsNull(attachment.getCommentId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        loadVersionForCaller(userId, comment.getVersionId());
        // AF C1 (3): /raw là presign inline ⇒ ép kiểu phục vụ bằng mime chuẩn đã lưu lúc gắn, không tin kiểu R2 lưu từ PUT.
        return r2Storage.presignViewObject(attachment.getR2Key(), ATTACHMENT_GET_TTL,
                xyz.hustlytasker.review.storage.ReviewMediaTypes.servedContentType(attachment.getMimeType()));
    }

    // ================================================================================ F08 C1 + RV E2 (khách tạo)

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

        // Cùng các guard của nhánh nhân viên ở trên, cố ý dùng LẠI y nguyên chứ không nới cho khách:
        // lý do của chúng là vật lý (không neo timecode vào một video chưa encode xong) và là
        // constraint DB (comment_range_needs_timecode), cả hai không phân biệt ai đang gõ.
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }
        String body = normalizeBody(request.getBody());
        List<CommentAttachmentInput> attachmentInputs = request.getAttachments() == null ? List.of() : request.getAttachments();
        requireSomething(body, request.getAnnotation(), attachmentInputs);
        validateTimecode(version, request.getTimecodeMs(), request.getDurationMs());
        // RV-4 phía khách (RV-21): cha phải sống, cùng version, là gốc, VÀ công khai — một reply công khai treo dưới comment
        // nội bộ là lộ luồng nội bộ ra /r/. Cùng một mã cho "không có" và "là nội bộ".
        if (request.getParentId() != null) {
            requireValidParent(request.getParentId(), version.getId(), true);
        }
        // Ảnh của khách nằm dưới đoạn chủ sở hữu của PHIÊN — một phiên không gắn được ảnh phiên khác đã PUT.
        List<CommentAttachment> attachments = claimAttachments(
                GUEST_KEY_OWNER_PREFIX + ctx.guest().getId(), version.getWorkspaceId(), attachmentInputs);

        ReviewComment comment = commentRepository.saveAndFlush(ReviewComment.builder()
                .versionId(version.getId())
                .parentId(request.getParentId())
                .body(body)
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
        attachClaimed(comment, attachments);
        commentRepository.incrementCommentCount(version.getId());

        AUDIT_LOG.info("event=REVIEW_GUEST_COMMENT_CREATE shareLinkId={} guestSessionId={} versionId={} commentId={} attachments={}",
                ctx.share().getId(), ctx.guest().getId(), version.getId(), comment.getId(), attachments.size());
        // UX core-flow B3: the client's comment reaches the task's editor and managers (in-app, after commit, burst rule) —
        // only through the task's client link, the rule T2 uses (a staff-made link's guest is not the client). Last step of
        // the write; T2's own reopen is unchanged.
        if (SharesServiceImpl.isTaskClientLink(ctx.share())) {
            guestCommentNotifier.posted(ctx.share().getTaskId(), version.getWorkspaceId(), comment);
        }

        return CommentResponse.fromEntity(comment,
                toAttachmentResponses(attachments, String.format(GUEST_ATTACHMENT_RAW_PATH_TEMPLATE, slug)), List.of(), true);
    }

    // ================================================================================ RV E1/E2 (khách đọc, sửa, xoá, reaction, ảnh)

    @Override
    @Transactional(readOnly = true)
    public List<CommentResponse> listGuestComments(String slug, String unlockToken, String guestToken, String versionId) {
        // requireShare (không phải resolveGate): đây là một lời gọi có kết quả đúng/sai, không phải màn hình để render.
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        ReviewVersion version = guestShareVersionResolver.resolve(share, versionId).version();
        GuestSession guest = guestSessionService.findGuestByToken(share.getId(), guestToken).orElse(null);
        // Chỉ internal=false — mặt kia của ranh giới isInternal (Q-RV-3 = b). Cũ nhất trước: một cuộc trao đổi đọc xuôi.
        List<ReviewComment> comments = commentRepository
                .findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(version.getId());
        return toResponses(comments, guestViewer(guest, slug));
    }

    @Override
    @Transactional
    public CommentResponse editGuestComment(String slug, String unlockToken, String guestToken, String commentId,
                                            EditCommentRequest request) {
        GuestCommentContext ctx = loadOwnGuestComment(slug, unlockToken, guestToken, commentId);
        applyEdit(ctx.comment(), request);
        AUDIT_LOG.info("event=REVIEW_GUEST_COMMENT_EDIT shareLinkId={} guestSessionId={} commentId={}",
                ctx.share().getId(), ctx.guest().getId(), commentId);
        return reload(commentId, guestViewer(ctx.guest(), slug));
    }

    @Override
    @Transactional
    public CommentResponse setGuestThreadResolved(String slug, String unlockToken, String guestToken, String commentId,
                                                  boolean resolved) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        if (!share.isAllowComments()) {
            throw new AppException(ErrorCode.GUEST_COMMENTS_DISABLED);
        }
        GuestSession guest = requireGuest(share, guestToken);
        GuestCommentContext ctx = loadPublicGuestComment(share, commentId, guest);
        if (ctx.comment().getParentId() != null) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_REPLY_NOT_RESOLVABLE);
        }
        if (ctx.comment().getGuestSessionId() == null) {
            throw new AppException(ErrorCode.GUEST_COMMENT_NOT_OWNER);
        }
        // resolvedById is a staff id — a guest leaves it null, which reads as "resolved by the client".
        int updated = resolved
                ? commentRepository.resolveRootIfOpen(commentId, LocalDateTime.now(clock), null)
                : commentRepository.reopenRootIfResolved(commentId);
        if (updated == 1) {
            AUDIT_LOG.info("event={} shareLinkId={} guestSessionId={} commentId={}",
                    resolved ? "REVIEW_GUEST_COMMENT_RESOLVE" : "REVIEW_GUEST_COMMENT_REOPEN",
                    share.getId(), guest.getId(), commentId);
        }
        return reload(commentId, guestViewer(guest, slug));
    }

    @Override
    @Transactional
    public CommentDeleteResponse deleteGuestComment(String slug, String unlockToken, String guestToken, String commentId) {
        GuestCommentContext ctx = loadOwnGuestComment(slug, unlockToken, guestToken, commentId);
        // Mọi reply dưới một gốc công khai đều công khai (kế thừa ở createComment) — xoá cây là xoá thứ chính khách thấy.
        int removed = softDeleteTree(ctx.comment(), ctx.version());
        AUDIT_LOG.info("event=REVIEW_GUEST_COMMENT_DELETE shareLinkId={} guestSessionId={} commentId={} removed={}",
                ctx.share().getId(), ctx.guest().getId(), commentId, removed);
        return CommentDeleteResponse.builder().id(commentId).removed(removed).build();
    }

    @Override
    @Transactional
    public List<CommentReactionResponse> addGuestReaction(String slug, String unlockToken, String guestToken, String commentId,
                                                          AddReactionRequest request) {
        GuestCommentContext ctx = loadPublicGuestComment(slug, unlockToken, commentId, requireGuest(slug, unlockToken, guestToken));
        String emoji = requireEmoji(request.getEmoji());
        String reactorKey = GUEST_REACTOR_PREFIX + ctx.guest().getId();
        int inserted = reactionRepository.insertIfAbsent(UUID.randomUUID().toString(), commentId, emoji,
                null, ctx.guest().getId(), reactorKey);
        if (inserted == 1) {
            AUDIT_LOG.info("event=REVIEW_GUEST_COMMENT_REACT shareLinkId={} guestSessionId={} commentId={}",
                    ctx.share().getId(), ctx.guest().getId(), commentId);
        }
        return reactionsOf(commentId, reactorKey);
    }

    @Override
    @Transactional
    public List<CommentReactionResponse> removeGuestReaction(String slug, String unlockToken, String guestToken,
                                                             String commentId, String emoji) {
        GuestCommentContext ctx = loadPublicGuestComment(slug, unlockToken, commentId, requireGuest(slug, unlockToken, guestToken));
        String reactorKey = GUEST_REACTOR_PREFIX + ctx.guest().getId();
        reactionRepository.deleteOwn(commentId, reactorKey, emoji.trim());
        return reactionsOf(commentId, reactorKey);
    }

    @Override
    @Transactional(readOnly = true)
    public InitiateCommentAttachmentResponse initiateGuestAttachment(String slug, String unlockToken, String guestToken,
                                                                     InitiateGuestCommentAttachmentRequest request) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        if (!share.isAllowComments()) {
            throw new AppException(ErrorCode.GUEST_COMMENTS_DISABLED);
        }
        GuestSession guest = requireGuest(share, guestToken);
        InitiateCommentAttachmentResponse response = presignAttachment(share.getWorkspaceId(),
                GUEST_KEY_OWNER_PREFIX + guest.getId(), request.getFileName(), request.getMimeType(), request.getSizeBytes());
        AUDIT_LOG.info("event=REVIEW_GUEST_COMMENT_ATTACHMENT_INITIATE shareLinkId={} guestSessionId={} attachmentId={}",
                share.getId(), guest.getId(), response.getAttachmentId());
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public String resolveGuestAttachmentRawUrl(String slug, String unlockToken, String attachmentId) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        CommentAttachment attachment = attachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_VERSION_NOT_IN_SHARE));
        // Ảnh của comment nội bộ không bao giờ rời khỏi /r/ — cùng mã với "không có".
        loadPublicGuestComment(share, attachment.getCommentId(), null);
        // AF C1 (3): /raw là presign inline ⇒ ép kiểu phục vụ bằng mime chuẩn đã lưu lúc gắn, không tin kiểu R2 lưu từ PUT.
        return r2Storage.presignViewObject(attachment.getR2Key(), ATTACHMENT_GET_TTL,
                xyz.hustlytasker.review.storage.ReviewMediaTypes.servedContentType(attachment.getMimeType()));
    }

    // ================================================================================ Chung — nhân viên

    /**
     * Thứ tự: comment sống → thành viên workspace của version (cùng một mã cho "không có" và "không phải của bạn") →
     * editor thấy được file (cùng mã đó) → workspace ACTIVE + khoá ghi theo gói. Vai trò trả về cho luật admin của D4.
     */
    private CommentContext loadCommentForWrite(String userId, String commentId) {
        ReviewComment comment = commentRepository.findByIdAndDeletedAtIsNull(commentId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(comment.getVersionId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        WorkspaceMember member = workspaceMemberRepository
                .findByUserIdAndWorkspaceId(userId, version.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        // Editor scope: cùng kiểm tra của loadVersionForCaller (đường đọc) — file không thuộc task/thư mục của editor thì
        // comment trên nó cũng như không có, kể cả comment do chính họ viết lúc còn được giao task.
        accessGuard.requireVersionAccess(userId, version);
        Workspace workspace = accessGuard.requireActiveWorkspace(version.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        return new CommentContext(comment, version, member.getRole());
    }

    private ReviewVersion loadVersionForCaller(String userId, String versionId) {
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(versionId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireVersionAccess(userId, version);
        return version;
    }

    // ================================================================================ Chung — khách

    /** Reaction/ảnh/sửa/xoá của khách đòi một phiên CÓ SẴN — không có nhánh danh tính inline như tạo comment (1163). */
    private GuestSession requireGuest(String slug, String unlockToken, String guestToken) {
        return requireGuest(guestShareGateService.requireShare(slug, unlockToken), guestToken);
    }

    private GuestSession requireGuest(ShareLink share, String guestToken) {
        return guestSessionService.findGuestByToken(share.getId(), guestToken)
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_IDENTITY_REQUIRED));
    }

    /** Comment công khai còn sống thuộc một version mà link này cho khách thấy — không thì 1164, cùng mã với "không có". */
    private GuestCommentContext loadPublicGuestComment(String slug, String unlockToken, String commentId, GuestSession guest) {
        return loadPublicGuestComment(guestShareGateService.requireShare(slug, unlockToken), commentId, guest);
    }

    private GuestCommentContext loadPublicGuestComment(ShareLink share, String commentId, GuestSession guest) {
        ReviewComment comment = commentRepository.findByIdAndDeletedAtIsNull(commentId)
                .filter(c -> !c.isInternal())
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_VERSION_NOT_IN_SHARE));
        ReviewVersion version = guestShareVersionResolver.resolve(share, comment.getVersionId()).version();
        return new GuestCommentContext(share, comment, version, guest);
    }

    /**
     * E2: sửa/xoá — thêm luật "của chính phiên mình" (1304, 403: comment công khai, khách vốn thấy nó).
     *
     * <p>RV J1: {@code allowComments} kiểm ở ĐÂY như tạo comment và initiate ảnh — kế hoạch E2 ghi "mọi đường ghi: requireShare +
     * allowComments (trừ reaction/raw)", bản E bỏ sót; bảng luật × đường đi của J1 mới thấy: nhân viên tắt bình luận mà khách vẫn
     * sửa/xoá được comment của mình. Reaction cố ý không kiểm (kế hoạch E2).
     */
    private GuestCommentContext loadOwnGuestComment(String slug, String unlockToken, String guestToken, String commentId) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        if (!share.isAllowComments()) {
            throw new AppException(ErrorCode.GUEST_COMMENTS_DISABLED);
        }
        GuestSession guest = requireGuest(share, guestToken);
        GuestCommentContext ctx = loadPublicGuestComment(share, commentId, guest);
        String authorSession = ctx.comment().getGuestSessionId();
        if (authorSession == null || !clientRecipientDirectory.sessionsOfSamePerson(guest.getId()).contains(authorSession)) {
            throw new AppException(ErrorCode.GUEST_COMMENT_NOT_OWNER);
        }
        return ctx;
    }

    // ================================================================================ Chung — luật dùng cả hai phía

    /** msg#11 — phải có ít nhất một trong ba. */
    private void requireSomething(String body, Object annotation, List<CommentAttachmentInput> attachments) {
        if (body.isEmpty() && annotation == null && attachments.isEmpty()) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_EMPTY);
        }
        requireAnnotationSize(annotation);
    }

    /**
     * {@code annotation} is free-form JSON (a drawing's strokes), stored as jsonb and returned with every comment list —
     * capped so one comment can't bloat every read of its version. The Velox review page's freehand strokes are a few KB.
     */
    private void requireAnnotationSize(Object annotation) {
        if (annotation == null) {
            return;
        }
        if (objectMapper.writeValueAsString(annotation).length() > MAX_ANNOTATION_CHARS) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_ANNOTATION_TOO_LARGE);
        }
    }

    /**
     * RV-4 — cha phải: còn sống, cùng version, là comment gốc (ERD "reply 1 cấp"); với khách thêm: công khai. Một mã 1296
     * cho mọi nhánh — đủ để client sửa, không đủ để dò comment của version khác.
     */
    private ReviewComment requireValidParent(String parentId, String versionId, boolean mustBePublic) {
        ReviewComment parent = commentRepository.findByIdAndDeletedAtIsNull(parentId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_COMMENT_PARENT_INVALID));
        if (!parent.getVersionId().equals(versionId) || parent.getParentId() != null
                || (mustBePublic && parent.isInternal())) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_PARENT_INVALID);
        }
        return parent;
    }

    /**
     * msg#11 "startFrame ngoài phạm vi" đọc theo mili-giây ({@code Q-RV-6}): mốc âm, hoặc quá độ dài video khi đã biết
     * (ảnh và video chưa có metadata thì không kiểm được — không chặn). Cặp {@code durationMs}/{@code timecodeMs} khớp
     * constraint DB {@code comment_range_needs_timecode} như trước.
     */
    private static void validateTimecode(ReviewVersion version, Integer timecodeMs, Integer durationMs) {
        if (durationMs != null && (timecodeMs == null || durationMs <= 0)) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        if (timecodeMs == null) {
            return;
        }
        if (timecodeMs < 0 || (version.getDurationMs() != null && timecodeMs > version.getDurationMs())) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_TIMECODE_OUT_OF_RANGE);
        }
        // Video-review R6 (V12, spec §3.7): a range must end inside the video too — start + length ≤ the version's length
        // when it is known. long arithmetic: two large ints must not wrap round into a "valid" negative end.
        if (durationMs != null && version.getDurationMs() != null
                && (long) timecodeMs + durationMs > version.getDurationMs()) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_TIMECODE_OUT_OF_RANGE);
        }
    }

    /** A document has pages, not a timeline — the upper bound of a PDF's own page count, far above any real review. */
    static final int MAX_PDF_PAGE = 10_000;

    /**
     * VX-E07: a page anchors a comment on a PDF, a timecode on a video — never both, and a page only on a PDF. A reply sits
     * in its parent's thread and carries no anchor of its own.
     */
    private static void validatePage(ReviewVersion version, Integer pageNumber, Integer timecodeMs, String parentId) {
        boolean pdf = version.getMediaKind() == ReviewMediaKind.PDF;
        if (pageNumber == null) {
            if (pdf && timecodeMs != null) {
                throw new AppException(ErrorCode.REVIEW_COMMENT_PAGE_INVALID);
            }
            return;
        }
        if (!pdf || parentId != null || timecodeMs != null || pageNumber < 1 || pageNumber > MAX_PDF_PAGE) {
            throw new AppException(ErrorCode.REVIEW_COMMENT_PAGE_INVALID);
        }
    }

    private void applyEdit(ReviewComment comment, EditCommentRequest request) {
        String body = normalizeBody(request.getBody());
        if (body.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        comment.setBody(body);
        comment.setEditedAt(LocalDateTime.now(clock));
        commentRepository.save(comment);
    }

    /** D4 — ERD: reply 1 cấp ⇒ cây của một gốc là chính nó + reply trực tiếp còn sống; xoá một reply chỉ xoá nó. */
    private int softDeleteTree(ReviewComment comment, ReviewVersion version) {
        List<String> ids = new ArrayList<>();
        ids.add(comment.getId());
        if (comment.getParentId() == null) {
            ids.addAll(commentRepository.findLiveReplyIds(comment.getId()));
        }
        int removed = commentRepository.softDeleteByIds(ids, LocalDateTime.now(clock));
        if (removed > 0) {
            commentRepository.decrementCommentCount(version.getId(), removed);
        }
        return removed;
    }

    private static String requireEmoji(String raw) {
        String emoji = raw == null ? "" : raw.trim();
        if (!isValidEmoji(emoji)) {
            throw new AppException(ErrorCode.REVIEW_REACTION_EMOJI_INVALID);
        }
        return emoji;
    }

    // ================================================================================ Chung — ảnh đính kèm

    /** D6/E2 — kiểm mime + kích thước khai, phát {@code attachmentId} và vé PUT dưới key của {@code ownerSegment}. */
    private InitiateCommentAttachmentResponse presignAttachment(String workspaceId, String ownerSegment, String fileName,
                                                                String mimeType, long sizeBytes) {
        String mime = canonicalAttachmentMime(mimeType);
        if (mime == null) {
            throw new AppException(ErrorCode.REVIEW_ATTACHMENT_NOT_IMAGE);
        }
        if (sizeBytes > MAX_ATTACHMENT_BYTES) {
            throw new AppException(ErrorCode.REVIEW_ATTACHMENT_TOO_LARGE);
        }
        String attachmentId = UUID.randomUUID().toString();
        String key = attachmentKey(workspaceId, ownerSegment, attachmentId, fileName);
        return InitiateCommentAttachmentResponse.builder()
                .attachmentId(attachmentId)
                .putUrl(r2Storage.presignPutObject(key, mime, ATTACHMENT_PUT_TTL))
                .mimeType(mime)
                .expiresAt(LocalDateTime.now(clock).plus(ATTACHMENT_PUT_TTL))
                .build();
    }

    /**
     * D3 — biến các {@code attachmentId} client khai thành hàng {@link CommentAttachment} CHƯA có {@code commentId}:
     * key R2 dựng lại từ (workspace, chủ sở hữu, id, tên) nên object của người khác không bao giờ khớp; HEAD lấy kích
     * thước thật; đọc 32 byte đầu để chắc đó là ảnh (client PUT với Content-Type tự khai, không tin). Trùng id trong cùng
     * request thì bỏ bản sau.
     */
    private List<CommentAttachment> claimAttachments(String ownerSegment, String workspaceId, List<CommentAttachmentInput> inputs) {
        if (inputs.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        List<CommentAttachment> out = new ArrayList<>();
        // AF A1.8: ảnh của nhân viên kiểm trần bằng SỐ THẬT ở claim (initiate chỉ có số khai). Khách qua link /r/ cố ý không
        // nhận BILLING_* (lộ trạng thái thanh toán của studio) — byte của họ vẫn được đếm vào usage của studio.
        String quotaProfileId = ownerSegment.startsWith(GUEST_KEY_OWNER_PREFIX) ? null
                : accessGuard.requireActiveWorkspace(workspaceId).getProfileId();
        for (CommentAttachmentInput input : inputs) {
            String attachmentId = input.getAttachmentId().trim();
            if (!seen.add(attachmentId)) {
                continue;
            }
            if (!UUID_PATTERN.matcher(attachmentId).matches()) {
                throw new AppException(ErrorCode.REVIEW_ATTACHMENT_NOT_UPLOADED);
            }
            String mime = canonicalAttachmentMime(input.getMimeType());
            if (mime == null) {
                throw new AppException(ErrorCode.REVIEW_ATTACHMENT_NOT_IMAGE);
            }
            // Kiểm "đã gắn" TRƯỚC khi hỏi R2: từ AF A1.4 key staging bị xoá ngay lúc gắn, nên hỏi R2 trước sẽ trả
            // NOT_UPLOADED cho một ảnh thật ra đã gắn xong — 1300 là câu trả lời đúng hơn.
            if (attachmentRepository.existsById(attachmentId)) {
                throw new AppException(ErrorCode.REVIEW_ATTACHMENT_ALREADY_CLAIMED);
            }
            String key = attachmentKey(workspaceId, ownerSegment, attachmentId, input.getFileName());
            R2Storage.StoredObject stored = r2Storage.headObject(key)
                    .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ATTACHMENT_NOT_UPLOADED));
            if (stored.sizeBytes() > MAX_ATTACHMENT_BYTES) {
                throw new AppException(ErrorCode.REVIEW_ATTACHMENT_TOO_LARGE);
            }
            if (quotaProfileId != null) {
                quotaService.assertCanStore(quotaProfileId, stored.sizeBytes());
            }
            byte[] head = r2Storage.readHead(key, MagicByteSniffer.BYTES_NEEDED);
            boolean looksRight = mime.startsWith("audio/")
                    ? MagicByteSniffer.looksLikeAudio(head)
                    : MagicByteSniffer.looksLike(head, ReviewMediaKind.IMAGE);
            if (!looksRight) {
                throw new AppException(ErrorCode.REVIEW_ATTACHMENT_NOT_IMAGE);
            }
            // AF A1.4 (D-AF-2, OPEN_ITEMS N43 (1)): vé PUT sống 1 giờ — PUT lại lên key staging sau khi gắn là tráo ảnh mọi người
            // đang xem. Copy server-side sang key cuối rồi xoá staging; janitor D6 vẫn đọc attachmentId ở đoạn thứ 4 của key cuối.
            // Transaction comment rollback sau bước này ⇒ key cuối mồ côi (id không có trong bảng) và janitor dọn nó sau 24 giờ.
            String servedKey = key.substring(0, key.lastIndexOf('/') + 1) + "final/" + key.substring(key.lastIndexOf('/') + 1);
            r2Storage.copyObject(key, servedKey);
            r2Storage.deleteObject(key);
            out.add(CommentAttachment.builder()
                    .id(attachmentId)
                    .r2Key(servedKey)
                    .fileName(input.getFileName().trim())
                    .mimeType(mime)
                    .sizeBytes(stored.sizeBytes())
                    .width(input.getWidth())
                    .height(input.getHeight())
                    .createdAt(LocalDateTime.now(clock))
                    .build());
        }
        return out;
    }

    /**
     * Q-RV-8 "gắn đúng một lần": 0 dòng nghĩa là attachmentId này đã thuộc comment khác (kể cả do một request song song
     * vừa thắng). Ném ⇒ cả transaction (comment + ảnh trước đó) rollback — không để lại comment nửa ảnh.
     */
    private void attachClaimed(ReviewComment comment, List<CommentAttachment> attachments) {
        for (CommentAttachment attachment : attachments) {
            int inserted = attachmentRepository.insertIfUnclaimed(attachment.getId(), comment.getId(), attachment.getR2Key(),
                    attachment.getFileName(), attachment.getMimeType(), attachment.getSizeBytes(),
                    attachment.getWidth(), attachment.getHeight());
            if (inserted == 0) {
                throw new AppException(ErrorCode.REVIEW_ATTACHMENT_ALREADY_CLAIMED);
            }
            attachment.setCommentId(comment.getId());
        }
    }

    /**
     * {@code review-attach/{workspaceId}/{chủ sở hữu}/{attachmentId}/{tên an toàn}} — chủ sở hữu là {@code userId} (nhân
     * viên) hoặc {@code guest-{guestSessionId}} (khách); janitor D6 đọc {@code attachmentId} ở đoạn thứ 4.
     */
    static String attachmentKey(String workspaceId, String ownerSegment, String attachmentId, String fileName) {
        String safe = UNSAFE_FILE_CHARS.matcher(fileName.trim()).replaceAll("_");
        if (safe.isEmpty() || safe.chars().allMatch(ch -> ch == '.' || ch == '_')) {
            safe = "image";
        }
        if (safe.length() > 120) {
            safe = safe.substring(0, 120);
        }
        return ATTACHMENT_KEY_PREFIX + workspaceId + "/" + ownerSegment + "/" + attachmentId + "/" + safe;
    }

    /** An image from the allowlist, or a voice note (Timeliner's mic) — canonical mime, else {@code null}. */
    static String canonicalAttachmentMime(String mimeType) {
        String image = canonicalImageMime(mimeType);
        return image != null ? image : ReviewMediaTypes.canonicalAudioMime(mimeType);
    }

    static String canonicalImageMime(String mimeType) {
        if (mimeType == null) {
            return null;
        }
        String base = mimeType.trim().toLowerCase(Locale.ROOT);
        int semicolon = base.indexOf(';');
        if (semicolon >= 0) {
            base = base.substring(0, semicolon).trim();
        }
        return IMAGE_MIME_CANONICAL.get(base);
    }

    /**
     * D5 — một emoji: ≤ 16 code point, mọi code point là emoji hoặc phần ghép của emoji (ZWJ, biến thể, tông da, chữ
     * tag của cờ), và có ít nhất một emoji thật. {@code Character.isEmoji*} là của Java 21 — không regex tự viết.
     */
    static boolean isValidEmoji(String emoji) {
        if (emoji == null || emoji.isEmpty() || emoji.codePointCount(0, emoji.length()) > MAX_EMOJI_CODE_POINTS) {
            return false;
        }
        boolean sawEmoji = false;
        for (int i = 0; i < emoji.length(); ) {
            int cp = emoji.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isEmoji(cp) || Character.isExtendedPictographic(cp)) {
                sawEmoji = true;
                continue;
            }
            boolean joiner = cp == 0x200D || cp == 0xFE0F || cp == 0xFE0E || Character.isEmojiModifier(cp)
                    || Character.isEmojiComponent(cp) || (cp >= 0xE0020 && cp <= 0xE007F);
            if (!joiner) {
                return false;
            }
        }
        return sawEmoji;
    }

    private static String normalizeBody(String body) {
        return body == null ? "" : body.trim();
    }

    // ================================================================================ Chung — DTO

    private CommentResponse reload(String commentId, Viewer viewer) {
        ReviewComment comment = commentRepository.findById(commentId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        return toResponses(List.of(comment), viewer).get(0);
    }

    private List<CommentReactionResponse> reactionsOf(String commentId, String myReactorKey) {
        return groupReactions(reactionRepository.findByCommentId(commentId), myReactorKey);
    }

    /** D2/E1 — DTO cho cả trang: hai query nạp ảnh + reaction theo lô, không N+1. */
    private List<CommentResponse> toResponses(List<ReviewComment> comments, Viewer viewer) {
        if (comments.isEmpty()) {
            return List.of();
        }
        List<String> ids = comments.stream().map(ReviewComment::getId).toList();
        Map<String, List<CommentAttachment>> attachmentsByComment = new HashMap<>();
        for (CommentAttachment a : attachmentRepository.findByCommentIdIn(ids)) {
            attachmentsByComment.computeIfAbsent(a.getCommentId(), k -> new ArrayList<>()).add(a);
        }
        Map<String, List<CommentReaction>> reactionsByComment = new HashMap<>();
        for (CommentReaction r : reactionRepository.findByCommentIdIn(ids)) {
            reactionsByComment.computeIfAbsent(r.getCommentId(), k -> new ArrayList<>()).add(r);
        }
        return comments.stream()
                .map(c -> CommentResponse.fromEntity(c,
                        toAttachmentResponses(attachmentsByComment.getOrDefault(c.getId(), List.of()), viewer.rawPathPrefix()),
                        groupReactions(reactionsByComment.getOrDefault(c.getId(), List.of()), viewer.reactorKey()),
                        viewer.owns(c)))
                .toList();
    }

    private static List<CommentAttachmentResponse> toAttachmentResponses(List<CommentAttachment> attachments, String rawPathPrefix) {
        return attachments.stream()
                .sorted(Comparator.comparing(CommentAttachment::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(CommentAttachment::getId))
                .map(a -> CommentAttachmentResponse.fromEntity(a, rawPathPrefix))
                .toList();
    }

    /** Gộp theo emoji, thứ tự = lần bấm đầu tiên của emoji đó. {@code myReactorKey} null (khách ẩn danh) ⇒ không gì là của tôi. */
    private static List<CommentReactionResponse> groupReactions(List<CommentReaction> reactions, String myReactorKey) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Set<String> mine = new HashSet<>();
        reactions.stream()
                .sorted(Comparator.comparing(CommentReaction::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(CommentReaction::getId))
                .forEach(r -> {
                    counts.merge(r.getEmoji(), 1, Integer::sum);
                    if (myReactorKey != null && myReactorKey.equals(r.getReactorKey())) {
                        mine.add(r.getEmoji());
                    }
                });
        return counts.entrySet().stream()
                .map(e -> CommentReactionResponse.builder()
                        .emoji(e.getKey())
                        .count(e.getValue())
                        .reactedByMe(mine.contains(e.getKey()))
                        .build())
                .toList();
    }
}
