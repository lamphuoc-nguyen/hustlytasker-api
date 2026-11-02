package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.util.IpUtil;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.AddReactionRequest;
import xyz.hustlytasker.review.dto.request.CreateGuestCommentRequest;
import xyz.hustlytasker.review.dto.request.EditCommentRequest;
import xyz.hustlytasker.review.dto.request.InitiateGuestCommentAttachmentRequest;
import xyz.hustlytasker.review.dto.response.CommentDeleteResponse;
import xyz.hustlytasker.review.dto.response.CommentReactionResponse;
import xyz.hustlytasker.review.dto.response.GuestNotificationStatusResponse;
import xyz.hustlytasker.review.dto.response.InitiateCommentAttachmentResponse;
import xyz.hustlytasker.review.dto.response.SignedUrlResponse;
import xyz.hustlytasker.review.dto.request.CreateGuestIdentityRequest;
import xyz.hustlytasker.review.dto.request.RequestGuestPinRequest;
import xyz.hustlytasker.review.dto.request.SubmitGuestDecisionRequest;
import xyz.hustlytasker.review.dto.request.UnlockShareRequest;
import xyz.hustlytasker.review.dto.request.UnsubscribeGuestRequest;
import xyz.hustlytasker.review.dto.request.VerifyGuestPinRequest;
import xyz.hustlytasker.review.dto.response.CommentResponse;
import xyz.hustlytasker.review.dto.response.GuestDecisionResponse;
import xyz.hustlytasker.review.dto.response.GuestIdentityResponse;
import xyz.hustlytasker.review.dto.response.GuestSubscriptionResponse;
import xyz.hustlytasker.review.dto.response.PlaybackTicketResponse;
import xyz.hustlytasker.review.dto.response.ShareContentResponse;
import xyz.hustlytasker.review.dto.response.ShareGateResponse;
import xyz.hustlytasker.review.dto.response.UnlockShareResponse;
import xyz.hustlytasker.review.dto.response.UnsubscribePreviewResponse;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.review.service.GuestDecisionService;
import xyz.hustlytasker.review.service.GuestShareGateService;
import xyz.hustlytasker.review.service.GuestSessionService;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.review.service.ReviewCommentService;
import xyz.hustlytasker.review.service.ReviewPlaybackService;

/**
 * F08 Giai đoạn B — the public {@code /r/[slug]} surface: gate, unlock, identity. No
 * {@code @AuthenticationPrincipal} anywhere in this controller, deliberately — every caller here is an
 * anonymous guest; identity (once it exists) travels as an opaque bearer token in a request header,
 * never through Spring Security's authenticated-user machinery.
 *
 * <p>Path prefix is {@code /api/v1/review/share/{slug}} (F08 A6), not the diagram's literal
 * {@code /api/r/{slug}} — matches the rest of the {@code review} module's routes.
 *
 * <p><b>Correction, 2026-08-26 (F08-16):</b> A2's write-up justified the bearer token partly by
 * claiming the API and the {@code /r/} page sit on <i>different hosts</i>. They do not.
 * {@code Caddyfile} routes {@code /api/*}, {@code /oauth2/*} and {@code /login/oauth2/*} to this
 * service and <b>every other path to the SPA on the same domain</b> ({@code hustlytasker.xyz}) —
 * deliberately, so that the frontend calling the API is same-origin and there is no CORS to
 * misconfigure. So a cookie here would have been same-site after all.
 * <b>The decision still stands on its second, independent reason</b>, which is the one that
 * actually matters: an opaque token whose sha256 lives in a table can be <b>revoked</b>, and a
 * signed cookie/JWT cannot. Keeping the wrong reason next to a right decision is how a future
 * reader "fixes" the decision by attacking the premise — hence this note rather than a quiet edit.
 *
 * <p>Two custom bearer-style headers, since a guest can be carrying two independent proofs at once
 * (unlocked the password gate, AND has an identity) and {@code Authorization} can only carry one:
 * {@code X-Guest-Token} for the identity session, {@code X-Share-Unlock-Token} for the password gate.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@Tag(name = "Guest Share API", description = "F08: cổng /r/[slug] cho khách xem/duyệt task")
public class GuestShareController {

    private final GuestShareGateService guestShareGateService;
    private final ClientFeedbackReopenService clientFeedbackReopenService;
    private final GuestSessionService guestSessionService;
    private final ReviewCommentService reviewCommentService;
    private final GuestDecisionService guestDecisionService;
    private final ReviewPlaybackService reviewPlaybackService;
    private final GuestSubscriptionService guestSubscriptionService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/review/share/{slug}/gate")
    @Operation(summary = "F08 B2, msg#2-8: bốn trạng thái cổng — not_found/revoked gộp chung một mã.")
    public ResponseEntity<ApiResponse<ShareGateResponse>> gate(
            @PathVariable String slug,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        // F08-4 (vòng review 5): endpoint này GHI DB mỗi lần trả OK (đếm view) và không có filter nào
        // chắn phía trước — xem RateLimitService.isShareGateAllowed để biết vì sao 60/phút/IP không
        // vướng quy tắc §1.1.
        if (!rateLimitService.isShareGateAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        GuestShareGateService.GateResult result = guestShareGateService.resolveGate(slug, unlockToken);
        ShareLink share = result.shareLink();
        boolean ok = result.status() == GuestShareGateService.GateStatus.OK;
        return ResponseEntity.ok(ApiResponse.success(ShareGateResponse.builder()
                .status(result.status().name())
                .allowComments(ok ? share.isAllowComments() : null)
                .allowDownload(ok ? share.isAllowDownload() : null)
                .showAllVersions(ok ? share.isShowAllVersions() : null)
                .build()));
    }

    @PostMapping("/api/v1/review/share/{slug}/unlock")
    @Operation(summary = "F08 B3, msg#10-15: xác minh mật khẩu link. OC B5: 5/60s theo (link, IP), trần chung 20/60s theo link và theo IP, failClosed.")
    public ResponseEntity<ApiResponse<UnlockShareResponse>> unlock(
            @PathVariable String slug,
            @Valid @RequestBody UnlockShareRequest request,
            HttpServletRequest httpRequest
    ) {
        String token = guestShareGateService.unlock(slug, request.getPassword(), IpUtil.extractClientIp(httpRequest));
        return ResponseEntity.ok(ApiResponse.success(UnlockShareResponse.builder().unlockToken(token).build()));
    }

    @GetMapping("/api/v1/review/share/{slug}/content")
    @Operation(summary = "F08 B6, msg#16: board của link — asset + version khách được xem. "
            + "Gọi SAU khi /gate trả OK; không đếm view lần thứ hai.")
    public ResponseEntity<ApiResponse<ShareContentResponse>> content(
            @PathVariable String slug,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isShareContentAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(guestShareGateService.getContent(slug, unlockToken)));
    }

    @PostMapping("/api/v1/review/share/{slug}/versions/{versionId}/playback")
    @Operation(summary = "F08 E1, vé xem Mux cho khách. KHÔNG cần danh tính — xem là đọc, không phải ghi.")
    public ResponseEntity<ApiResponse<PlaybackTicketResponse>> guestPlayback(
            @PathVariable String slug,
            @PathVariable String versionId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestPlaybackAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        // POST chứ không GET dù đây là thao tác đọc: mỗi lời gọi PHÁT RA một vé mới có chữ ký và
        // hạn dùng — không phải thứ để proxy/browser cache lại như một tài nguyên. Cùng lựa chọn
        // với các endpoint mint token khác của dự án.
        return ResponseEntity.ok(ApiResponse.success(
                reviewPlaybackService.issueGuestTicket(slug, unlockToken, versionId)));
    }

    @PostMapping("/api/v1/review/share/{slug}/comments")
    @Operation(summary = "F08 C1, msg#18-27: khách bình luận theo timecode trên một version của link.")
    public ResponseEntity<ApiResponse<CommentResponse>> createGuestComment(
            @PathVariable String slug,
            @Valid @RequestBody CreateGuestCommentRequest request,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        // msg#19: HAI cửa sổ, cả hai đều phải qua. Gọi cả hai kể cả khi cái đầu đã trượt thì sai —
        // && short-circuit là cố ý: một request đã bị từ chối không nên tiêu tốn ô của cửa sổ giờ.
        String ip = IpUtil.extractClientIp(httpRequest);
        if (!rateLimitService.isGuestCommentPerMinuteAllowed(ip)
                || !rateLimitService.isGuestCommentPerHourAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        CommentResponse response = reviewCommentService.createGuestComment(
                slug, unlockToken, guestToken, request, httpRequest.getHeader("User-Agent"));
        // Spec v2 §7.2 T2 step 4: the page shows at once when these notes reach the team — read after the comment
        // committed, from the same window the reopen job uses — only on the task's client link (a staff-made link's guest
        // is not the client, §7.2 T2 step 6). A failed read must not turn a saved comment into an error.
        try {
            response.setReopensAt(clientFeedbackReopenService.reopensAtForGuestComment(slug, response.getVersionId()));
        } catch (RuntimeException e) {
            log.warn("T2: reopensAt unavailable for versionId={}", response.getVersionId(), e);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/review/share/{slug}/decision")
    @Operation(summary = "F08 C3-C9, msg#28-60: khách duyệt / yêu cầu sửa. Bấm lại đúng nút cũ là 200 no-op.")
    public ResponseEntity<ApiResponse<GuestDecisionResponse>> submitDecision(
            @PathVariable String slug,
            @Valid @RequestBody SubmitGuestDecisionRequest request,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        // msg#31-32: r:decision 5/60s.
        if (!rateLimitService.isGuestDecisionAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        GuestDecisionResponse response = guestDecisionService.submit(
                slug, unlockToken, guestToken, request, httpRequest.getHeader("User-Agent"));
        // msg#59 luôn 200 — kể cả nhánh no-op (changed=false). 201 sẽ sai cho cả hai nhánh: không có
        // tài nguyên nào được TẠO, một trạng thái được đổi.
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/review/share/{slug}/identity")
    @Operation(summary = "F08 B4, msg#23-26: tạo GuestSession, trả token thô đúng một lần.")
    public ResponseEntity<ApiResponse<GuestIdentityResponse>> createIdentity(
            @PathVariable String slug,
            @Valid @RequestBody CreateGuestIdentityRequest request,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestIdentityAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        // requireShare (không phải resolveGate): tạo identity là một THAO TÁC, không phải xem trang —
        // link chết/hết hạn/chưa unlock phải chặn ở đây bằng lỗi thật, không phải một GateResponse.
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        String userAgent = httpRequest.getHeader("User-Agent");
        String email = request.getEmail() == null ? "" : request.getEmail().trim();
        GuestSessionService.IdentityResult result = guestSessionService.createGuestSession(
                share.getId(), request.getName(), email, userAgent);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(GuestIdentityResponse.builder()
                .guestToken(result.rawToken())
                .name(result.guestSession().getName())
                .email(result.guestSession().getEmail())
                .build()));
    }

    // ============================================================================ Giai đoạn D

    @PostMapping("/api/v1/review/share/{slug}/subscribe/request-pin")
    @Operation(summary = "F08 D2: xin lại mã xác minh email. Mã cũ còn sống bị huỷ ngay khi mã mới phát ra.")
    public ResponseEntity<ApiResponse<Void>> requestGuestPin(
            @PathVariable String slug,
            @Valid @RequestBody RequestGuestPinRequest request,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        // HAI cửa sổ (email + IP), tính CẢ HAI rồi mới ||. Short-circuit ở đây là bug F01-9 nguyên
        // văn: vế thứ hai không bao giờ tăng bộ đếm nên trần thật của nó cao hơn con số đã khai.
        String ip = IpUtil.extractClientIp(httpRequest);
        boolean emailAllowed = rateLimitService.isGuestPinRequestAllowedByEmail(request.getEmail());
        boolean ipAllowed = rateLimitService.isGuestPinRequestAllowedByIp(ip);
        if (!emailAllowed || !ipAllowed) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        guestSubscriptionService.requestGuestPin(slug, unlockToken, request.getEmail(), ip);
        // 200 rỗng, KHÔNG tiết lộ gì về việc email đó có đăng ký chờ nào hay không — cùng lý lẽ
        // "generic response" của forgotPassword ở F01.
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/api/v1/review/share/{slug}/subscribe/verify-pin")
    @Operation(summary = "F08 D2: nhập mã. Sai 5 lần thì mã chết và phải xin mã mới.")
    public ResponseEntity<ApiResponse<GuestSubscriptionResponse>> verifyGuestPin(
            @PathVariable String slug,
            @Valid @RequestBody VerifyGuestPinRequest request,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        if (!rateLimitService.isGuestPinVerifyAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                guestSubscriptionService.verifyGuestPin(slug, unlockToken, request.getEmail(), request.getCode(), ip)));
    }

    // Hai endpoint huỷ đăng ký KHÔNG có {slug}: token 256-bit đã tự xác định đúng một dòng đăng ký,
    // và khách bấm link trong hộp thư nhiều tháng sau không nên phải mang theo slug lẫn unlock token.
    // Vẫn nằm dưới /api/v1/review/share/** nên đã sẵn public + miễn CSRF, không cần đụng SecurityConfig.

    @GetMapping("/api/v1/review/share/unsubscribe")
    @Operation(summary = "F08 D3: XEM TRƯỚC, không đổi gì. GET không được có tác dụng phụ — xem POST bên dưới.")
    public ResponseEntity<ApiResponse<UnsubscribePreviewResponse>> previewUnsubscribe(
            @RequestParam String token,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestUnsubscribeAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(guestSubscriptionService.previewUnsubscribe(token)));
    }

    @PostMapping("/api/v1/review/share/unsubscribe")
    @Operation(summary = "F08 D3: huỷ thật. Bấm lại link cũ lần nữa vẫn là 200, không phải lỗi.")
    public ResponseEntity<ApiResponse<GuestSubscriptionResponse>> unsubscribe(
            @Valid @RequestBody UnsubscribeGuestRequest request,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestUnsubscribeAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        // Token trong BODY chứ không phải query string (lựa chọn của user 2026-08-26): giữ nó khỏi
        // access log của Caddy và khỏi header Referer khi trang portal điều hướng tiếp.
        return ResponseEntity.ok(ApiResponse.success(
                guestSubscriptionService.unsubscribeGuestByToken(request.getToken())));
    }

    // ================================================================================ RV E1/E2 — comment phía khách

    @GetMapping("/api/v1/review/share/{slug}/versions/{versionId}/comments")
    @Operation(summary = "RV E1 (RV-17): comment CÔNG KHAI của một version trong link, cũ nhất trước, kèm ảnh + reaction. "
            + "X-Guest-Token tuỳ chọn để tô mine/reactedByMe. Đọc được cả khi link tắt bình luận.")
    public ResponseEntity<ApiResponse<java.util.List<CommentResponse>>> listGuestComments(
            @PathVariable String slug,
            @PathVariable String versionId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isShareContentAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                reviewCommentService.listGuestComments(slug, unlockToken, guestToken, versionId)));
    }

    @PatchMapping("/api/v1/review/share/{slug}/comments/{commentId}")
    @Operation(summary = "RV E2: khách sửa comment của chính phiên mình (khác phiên ⇒ 1304).")
    public ResponseEntity<ApiResponse<CommentResponse>> editGuestComment(
            @PathVariable String slug,
            @PathVariable String commentId,
            @Valid @RequestBody EditCommentRequest request,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        requireGuestCommentWindows(httpRequest);
        return ResponseEntity.ok(ApiResponse.success(
                reviewCommentService.editGuestComment(slug, unlockToken, guestToken, commentId, request)));
    }

    @DeleteMapping("/api/v1/review/share/{slug}/comments/{commentId}")
    @Operation(summary = "RV E2: khách xoá mềm comment của chính phiên mình; gốc kéo theo reply còn sống.")
    public ResponseEntity<ApiResponse<CommentDeleteResponse>> deleteGuestComment(
            @PathVariable String slug,
            @PathVariable String commentId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        requireGuestCommentWindows(httpRequest);
        return ResponseEntity.ok(ApiResponse.success(
                reviewCommentService.deleteGuestComment(slug, unlockToken, guestToken, commentId)));
    }

    @PostMapping("/api/v1/review/share/{slug}/comments/{commentId}/resolve")
    @Operation(summary = "Velox: khách đánh dấu xong một thread CỦA PHÍA KHÁCH (mọi khách trên link, không chỉ tác giả). "
            + "Thread của nhân viên ⇒ 1304; reply ⇒ lỗi reply không resolve được; tắt bình luận ⇒ bị chặn.")
    public ResponseEntity<ApiResponse<CommentResponse>> resolveGuestThread(
            @PathVariable String slug,
            @PathVariable String commentId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        requireGuestCommentWindows(httpRequest);
        return ResponseEntity.ok(ApiResponse.success(
                reviewCommentService.setGuestThreadResolved(slug, unlockToken, guestToken, commentId, true)));
    }

    @DeleteMapping("/api/v1/review/share/{slug}/comments/{commentId}/resolve")
    @Operation(summary = "Velox: khách mở lại một thread phía khách đã xong. Cùng luật với resolve.")
    public ResponseEntity<ApiResponse<CommentResponse>> reopenGuestThread(
            @PathVariable String slug,
            @PathVariable String commentId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        requireGuestCommentWindows(httpRequest);
        return ResponseEntity.ok(ApiResponse.success(
                reviewCommentService.setGuestThreadResolved(slug, unlockToken, guestToken, commentId, false)));
    }

    @PostMapping("/api/v1/review/share/{slug}/comments/{commentId}/reactions")
    @Operation(summary = "RV E2: khách thêm emoji lên comment công khai — cần X-Guest-Token có sẵn (thiếu ⇒ 1163). Bấm lại là no-op.")
    public ResponseEntity<ApiResponse<java.util.List<CommentReactionResponse>>> addGuestReaction(
            @PathVariable String slug,
            @PathVariable String commentId,
            @Valid @RequestBody AddReactionRequest request,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestReactionAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                reviewCommentService.addGuestReaction(slug, unlockToken, guestToken, commentId, request)));
    }

    @DeleteMapping("/api/v1/review/share/{slug}/comments/{commentId}/reactions/{emoji}")
    @Operation(summary = "RV E2: khách gỡ reaction của chính mình. Không có thì trả nguyên trạng.")
    public ResponseEntity<ApiResponse<java.util.List<CommentReactionResponse>>> removeGuestReaction(
            @PathVariable String slug,
            @PathVariable String commentId,
            @PathVariable String emoji,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestReactionAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                reviewCommentService.removeGuestReaction(slug, unlockToken, guestToken, commentId, emoji)));
    }

    @PostMapping("/api/v1/review/share/{slug}/comment-attachments/initiate")
    @Operation(summary = "RV E2: vé PUT R2 (1 giờ) cho ảnh đính kèm của khách — cần X-Guest-Token có sẵn, link phải cho bình luận; "
            + "30 lượt/giờ/IP.")
    public ResponseEntity<ApiResponse<InitiateCommentAttachmentResponse>> initiateGuestAttachment(
            @PathVariable String slug,
            @Valid @RequestBody InitiateGuestCommentAttachmentRequest request,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestAttachmentInitiateAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
                reviewCommentService.initiateGuestAttachment(slug, unlockToken, guestToken, request)));
    }

    @GetMapping("/api/v1/review/share/{slug}/comment-attachments/{attachmentId}/raw")
    @Operation(summary = "RV E2: ảnh đính kèm của một comment công khai trong link ⇒ 302 sang R2 ký 15 phút. Ảnh của comment "
            + "nội bộ ⇒ 1164 như 'không có'.")
    public ResponseEntity<Void> guestAttachmentRaw(
            @PathVariable String slug,
            @PathVariable String attachmentId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isShareContentAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        String url = reviewCommentService.resolveGuestAttachmentRawUrl(slug, unlockToken, attachmentId);
        return ResponseEntity.status(HttpStatus.FOUND).location(java.net.URI.create(url)).build();
    }

    // ================================================================================ RV E3/E4/E6

    @GetMapping("/api/v1/review/share/{slug}/versions/{versionId}/download-url")
    @Operation(summary = "RV E3: URL tải bản gốc (ký 15 phút). Link phải allowDownload (1305); downloadOnlyWhenApproved thì bản "
            + "phải APPROVED (1306); chưa READY ⇒ 1152.")
    public ResponseEntity<ApiResponse<SignedUrlResponse>> guestDownloadUrl(
            @PathVariable String slug,
            @PathVariable String versionId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestDownloadAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                reviewPlaybackService.issueGuestDownloadUrl(slug, unlockToken, versionId)));
    }

    @GetMapping("/api/v1/review/share/{slug}/versions/{versionId}/view-url")
    @Operation(summary = "RV E4 (Q-RV-11) + AF C3 (N45 (2)): URL xem ảnh (ký 15 phút) — chỉ ảnh; video dùng vé playback (1307). "
            + "Khách tải được bản này (allowDownload và, nếu bật 'chỉ tải khi đã duyệt', bản đã APPROVED) ⇒ bản gốc; ngược lại ⇒ "
            + "bản preview ~1600px `image/webp`. Chưa có preview ⇒ 409/1341 (thử lại sau vài giây); không tạo được preview "
            + "(ảnh quá lớn/hỏng) ⇒ 409/1342. Không bao giờ trả bản gốc khi link không cho tải.")
    public ResponseEntity<ApiResponse<SignedUrlResponse>> guestViewUrl(
            @PathVariable String slug,
            @PathVariable String versionId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isGuestPlaybackAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                reviewPlaybackService.issueGuestViewUrl(slug, unlockToken, versionId)));
    }

    @GetMapping("/api/v1/review/share/{slug}/notifications")
    @Operation(summary = "RV E6: phiên khách (X-Guest-Token bắt buộc) có đang nhận thư về asset này không. Asset phải trong link.")
    public ResponseEntity<ApiResponse<GuestNotificationStatusResponse>> guestNotificationStatus(
            @PathVariable String slug,
            @RequestParam String assetId,
            @RequestHeader(value = "X-Share-Unlock-Token", required = false) String unlockToken,
            @RequestHeader(value = "X-Guest-Token", required = false) String guestToken,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isShareContentAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                guestSubscriptionService.getGuestNotificationStatus(slug, unlockToken, guestToken, assetId)));
    }

    /** E2: sửa/xoá dùng lại hai cửa sổ của tạo comment (msg#19) — cùng loại thao tác, cùng chi phí. */
    private void requireGuestCommentWindows(HttpServletRequest httpRequest) {
        String ip = IpUtil.extractClientIp(httpRequest);
        if (!rateLimitService.isGuestCommentPerMinuteAllowed(ip) || !rateLimitService.isGuestCommentPerHourAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
