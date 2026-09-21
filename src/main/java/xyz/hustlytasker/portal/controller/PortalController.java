package xyz.hustlytasker.portal.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import lombok.extern.slf4j.Slf4j;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.util.IpUtil;
import xyz.hustlytasker.portal.dto.request.PostTaskCommentRequest;
import xyz.hustlytasker.portal.dto.request.RequestChangesRequest;
import xyz.hustlytasker.portal.dto.request.RequestNotifyEmailRequest;
import xyz.hustlytasker.portal.dto.request.SubmitClientRequestRequest;
import xyz.hustlytasker.portal.dto.request.SubmitRatingRequest;
import xyz.hustlytasker.portal.dto.request.ToggleReactionRequest;
import xyz.hustlytasker.portal.dto.request.UnlockPortalRequest;
import xyz.hustlytasker.portal.dto.request.UnsubscribeNotifyEmailRequest;
import xyz.hustlytasker.portal.dto.request.VerifyNotifyEmailRequest;
import xyz.hustlytasker.portal.dto.response.PortalClientRequestResponse;
import xyz.hustlytasker.portal.dto.response.PortalCommentResponse;
import xyz.hustlytasker.portal.dto.response.PortalDocumentLink;
import xyz.hustlytasker.portal.dto.response.PortalDocumentResponse;
import xyz.hustlytasker.portal.dto.response.PortalNotifySubscriptionResponse;
import xyz.hustlytasker.portal.dto.response.PortalRatingResponse;
import xyz.hustlytasker.portal.dto.response.PortalRequestSummaryResponse;
import xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse;
import xyz.hustlytasker.portal.dto.response.PortalUnsubscribePreviewResponse;
import xyz.hustlytasker.portal.dto.response.UnlockPortalResponse;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.portal.service.ClientCommentService;
import xyz.hustlytasker.portal.service.ClientDecisionService;
import xyz.hustlytasker.portal.service.ClientPortalSubscriptionService;
import xyz.hustlytasker.portal.service.ClientRatingService;
import xyz.hustlytasker.portal.service.ClientShareLinkAuthService;
import xyz.hustlytasker.portal.service.ClientTaskRequestService;
import xyz.hustlytasker.portal.service.PortalDocumentService;
import xyz.hustlytasker.portal.service.PortalInvoiceService;
import xyz.hustlytasker.portal.service.PortalSnapshotService;
import xyz.hustlytasker.portal.service.ShareLinkScope;

import java.util.List;
import java.util.Set;

/**
 * F09 · client portal, {@code /api/v1/portal/share/{token}/**}.
 *
 * <p><b>Token nằm trong PATH, không trong header</b> — khác hẳn F08, nơi khách gửi
 * {@code X-Guest-Token}. Lý do là hình dạng của chính sản phẩm: khách F09 mở đúng một URL nhận qua email
 * và không có bước nào để đính header vào; token <i>là</i> địa chỉ trang. Hệ quả bảo mật phải biết:
 * <b>token sẽ nằm trong access log và trong Referer</b>. Đó là đánh đổi của thiết kế legacy, không phải
 * sơ suất — và là lý do {@code ClientShareLink} có {@code revokedAt}: thu hồi được là biện pháp bù.
 *
 * <p>Không có {@code @AuthenticationPrincipal} ở bất kỳ đâu trong file này, cố ý: mọi request tới đây là
 * khách ẩn danh. Path đã được khai ở <b>cả</b> {@code publicPaths} <b>lẫn</b>
 * {@code csrf.ignoringRequestMatchers} (B6) — thiếu vế sau thì mọi POST của cụm 2/3/4 sẽ ăn 403 rỗng.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@Tag(name = "F09 · Client portal", description = "Cổng khách hàng — /share/{token}")
public class PortalController {

    private final ClientShareLinkAuthService authService;
    private final PortalSnapshotService snapshotService;
    private final PortalInvoiceService invoiceService;
    private final RateLimitService rateLimitService;
    private final xyz.hustlytasker.portal.pdf.InvoicePdfRenderer invoicePdfRenderer;
    private final ClientDecisionService decisionService;
    private final ClientCommentService commentService;
    private final ClientTaskRequestService clientTaskRequestService;
    private final ClientRatingService ratingService;
    private final ClientPortalSubscriptionService subscriptionService;
    private final PortalDocumentService documentService;
    private final xyz.hustlytasker.portal.service.PortalConversationService conversationService;

    /**
     * msg#1–13. {@code recordAccess = true} CHỈ ở đây — mọi action về sau resolve lại token nhưng không
     * được bơm thêm {@code accessCount}.
     *
     * <p>Rate limit nằm trong {@code resolveShareToken}, không lặp lại ở controller: mọi endpoint của F09
     * đều đi qua đó, nên đặt ở một chỗ là đủ và không thể quên.
     */
    /**
     * H7 — đổi mật khẩu của link lấy token mở khoá. Khuôn {@code POST /api/v1/review/share/{slug}/unlock}
     * của F08 B3.
     *
     * <p><b>Không có endpoint "link này có cần mật khẩu không?"</b>, và đừng thêm. Client biết được điều
     * đó theo đúng cách F08 làm: gọi trang chính, gặp {@code PORTAL_PASSPHRASE_REQUIRED} (401) thì hiện
     * ô nhập mật khẩu. Một endpoint hỏi trước sẽ nói cho bất kỳ ai cầm token biết link nào được bảo vệ,
     * mà không phải đoán đúng mật khẩu nào.
     *
     * <p><b>Rate limit ở trong service, không ở đây</b> — cùng lý do {@code resolveShareToken} giữ
     * limiter của nó bên trong: hai bucket (theo IP và theo tokenHash) phải chạy TRƯỚC khi chạm DB, và
     * bucket theo tokenHash cần chính giá trị băm mà service tính. Xem
     * {@code RateLimitService.isPortalUnlockAllowed}.
     */
    @PostMapping("/api/v1/portal/share/{token}/unlock")
    @Operation(summary = "H7: mở khoá link có đặt mật khẩu. 403 nếu sai mật khẩu (và cả khi link không "
            + "đặt mật khẩu — cố ý, xem javadoc); 404 cho mọi lỗi thuộc về link; 429 khi vượt trần.")
    public ResponseEntity<ApiResponse<UnlockPortalResponse>> unlock(
            @PathVariable String token,
            @Valid @RequestBody UnlockPortalRequest request,
            HttpServletRequest httpRequest
    ) {
        String unlockToken = authService.unlock(
                token, request.getPassphrase(), IpUtil.extractClientIp(httpRequest));
        return ResponseEntity.ok(ApiResponse.success(
                UnlockPortalResponse.builder().unlockToken(unlockToken).build()));
    }

    @GetMapping("/api/v1/portal/share/{token}")
    @Operation(summary = "F09 B7, msg#1-13: snapshot của portal — task + hoá đơn trong phạm vi token. "
            + "Mọi lỗi token trả CÙNG một mã 404 (msg#4-5).")
    public ResponseEntity<ApiResponse<PortalSnapshotResponse>> snapshot(
            @PathVariable String token,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        ShareLinkScope scope = authService.resolveShareToken(
                token, true, IpUtil.extractClientIp(httpRequest), unlockToken);
        return ResponseEntity.ok(ApiResponse.success(snapshotService.build(scope)));
    }

    /**
     * msg#45–55 — tải PDF hoá đơn.
     *
     * <p><b>Thứ tự nhánh là nguyên văn diagram và KHÔNG được đảo:</b>
     * <ol>
     *   <li>msg#46-47 resolve token — hỏng thì 404 đồng nhất (và {@code recordAccess=false}: tải hoá đơn
     *       không phải một lượt "mở portal", msg#2 chỉ đếm ở trang chính).</li>
     *   <li>msg#48 rate limit → <b>429 kèm {@code Retry-After}</b>. Đây là chỗ F09 cố ý làm NGƯỢC với
     *       chính cổng của nó, nơi vượt trần trả 404 — xem {@code RateLimitService.isPortalInvoicePdfAllowed}.</li>
     *   <li>msg#49 hoá đơn ngoài phạm vi → 404 <i>đồng nhất</i> với "không tồn tại".</li>
     *   <li>msg#50-51 có {@code filePath} và không VOID → 302 về file gốc; ngược lại rơi xuống render.</li>
     * </ol>
     *
     * <p>msg#52-55 dựng lại PDF bằng OpenPDF (LGPL — quyết định của user, lý do chọn ghi ở {@code pom.xml}).
     * Nguồn là ảnh chụp lúc phát hành, không join sống (A6), nên hoá đơn cũ in đúng thông tin của thời
     * điểm đó.
     *
     * <p>{@code Cache-Control: private, no-store} (msg#55) đặt trên MỌI nhánh trả về, kể cả redirect:
     * Caddy đứng ngay trước endpoint này (F08 B8), và một tài liệu tài chính không được nằm lại ở bất kỳ
     * proxy trung gian nào.
     */
    @GetMapping("/api/v1/portal/share/{token}/invoices/{invoiceId}/pdf")
    @Operation(summary = "F09 cụm 5, msg#45-55: PDF hoá đơn. 429 khi vượt trần (khác cổng, vốn trả 404); "
            + "ngoài phạm vi trả 404 giống hệt không tồn tại.")
    public ResponseEntity<?> invoicePdf(
            @PathVariable String token,
            @PathVariable String invoiceId,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);

        if (!rateLimitService.isPortalInvoicePdfAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        InvoicePortalQuery.InvoiceView invoice = invoiceService.requireInvoiceInScope(scope, invoiceId);
        PortalInvoiceService.ServeDecision decision = invoiceService.decideHowToServe(invoice);

        if (decision.useStoredFile()) {
            // msg#50-51. `filePath` là dữ liệu legacy chưa có code Java nào ghi, nên ĐỊNH DẠNG của nó
            // chưa xác minh được — xem checklist §2. Chỉ redirect khi nó thực sự là một URL tuyệt đối;
            // một khoá lưu trữ tương đối mà đem làm Location sẽ thành redirect gãy, im lặng.
            String loc = decision.storedFileLocation();
            if (loc.startsWith("http://") || loc.startsWith("https://")) {
                invoiceService.auditDownload(scope, invoice, false);
                return ResponseEntity.status(HttpStatus.FOUND)
                        .header(HttpHeaders.LOCATION, loc)
                        .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                        .build();
            }
            log.warn("portal.invoice.stored_path_not_absolute invoiceId={} — rơi xuống nhánh render", invoiceId);
        }

        // msg#52-55 — dựng lại từ dữ liệu. Nguồn là ảnh chụp lúc phát hành (A6), không join sống.
        byte[] pdf = invoicePdfRenderer.render(invoiceService.loadForPdf(invoice));
        invoiceService.auditDownload(scope, invoice, true);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename=\"" + safeFilename(invoice.invoiceNumber()) + ".pdf\"")
                .body(pdf);
    }

    // ============================================================ Giai đoạn C — cụm 2/3 (msg#14-33)

    @PostMapping("/api/v1/portal/share/{token}/tasks/{taskId}/approve")
    @Operation(summary = "F09 C2, msg#14-25: khách duyệt deliverable. canApprove=false đóng cả endpoint này.")
    public ResponseEntity<ApiResponse<Void>> approveDeliverable(
            @PathVariable String token,
            @PathVariable String taskId,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalDecisionAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        decisionService.approveDeliverable(scope, taskId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/api/v1/portal/share/{token}/tasks/{taskId}/request-changes")
    @Operation(summary = "F09 C3, msg#26-33: khách yêu cầu chỉnh sửa — qua cùng gate với approve.")
    public ResponseEntity<ApiResponse<Void>> requestChanges(
            @PathVariable String token,
            @PathVariable String taskId,
            @Valid @RequestBody RequestChangesRequest request,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalDecisionAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        decisionService.requestChanges(scope, taskId, request.getFeedback());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    // ============================================================ C5 — bình luận/reaction

    @GetMapping("/api/v1/portal/share/{token}/tasks/{taskId}/comments")
    @Operation(summary = "F09 C5: feed bình luận visibility=CLIENT của một Task.")
    public ResponseEntity<ApiResponse<List<PortalCommentResponse>>> listComments(
            @PathVariable String token,
            @PathVariable String taskId,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        ShareLinkScope scope = authService.resolveShareToken(token, false, IpUtil.extractClientIp(httpRequest), unlockToken);
        return ResponseEntity.ok(ApiResponse.success(commentService.listComments(scope, taskId)));
    }

    @PostMapping("/api/v1/portal/share/{token}/tasks/{taskId}/comments")
    @Operation(summary = "F09 C5: khách viết bình luận trên một Task — luôn authorType=CLIENT, visibility=CLIENT.")
    public ResponseEntity<ApiResponse<PortalCommentResponse>> postComment(
            @PathVariable String token,
            @PathVariable String taskId,
            @Valid @RequestBody PostTaskCommentRequest request,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalCommentPerMinuteAllowed(ip) || !rateLimitService.isPortalCommentPerHourAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                commentService.postComment(scope, taskId, request.getBody(), request.getParentId())));
    }

    @PostMapping("/api/v1/portal/share/{token}/comments/{commentId}/reactions")
    @Operation(summary = "F09 C5: toggle reaction — đã thả thì gỡ, chưa thả thì thêm.")
    public ResponseEntity<ApiResponse<Void>> toggleReaction(
            @PathVariable String token,
            @PathVariable String commentId,
            @Valid @RequestBody ToggleReactionRequest request,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalReactionAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        commentService.toggleReaction(scope, commentId, request.getEmoji());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    // ============================================================ VX-D30 — the brand's conversation with the team

    @GetMapping("/api/v1/portal/share/{token}/conversation")
    @Operation(summary = "VX-D30: the brand's conversation with the team, oldest first (`before` = older page)")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.discussion.api.ClientConversationPort.Page>> readConversation(
            @PathVariable String token,
            @RequestParam(required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
            java.time.LocalDateTime before,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        ShareLinkScope scope = authService.resolveShareToken(token, false, IpUtil.extractClientIp(httpRequest), unlockToken);
        return ResponseEntity.ok(ApiResponse.success(conversationService.read(scope, before)));
    }

    @PostMapping("/api/v1/portal/share/{token}/conversation")
    @Operation(summary = "VX-D30: write to the team (Commenter/Approver links; a Viewer link gets 1387)")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.discussion.api.ClientConversationPort.PortalMessage>> postConversation(
            @PathVariable String token,
            @Valid @RequestBody PostTaskCommentRequest request,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        // The same buckets as task comments: one person typing into either shares one budget.
        if (!rateLimitService.isPortalCommentPerMinuteAllowed(ip) || !rateLimitService.isPortalCommentPerHourAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(conversationService.post(scope, request.getBody())));
    }

    // ============================================================ Giai đoạn D

    @PostMapping("/api/v1/portal/share/{token}/tasks/{taskId}/rating")
    @Operation(summary = "F09 D2: chấm sao — chỉ từ Approved, một lần duy nhất mỗi task.")
    public ResponseEntity<ApiResponse<PortalRatingResponse>> submitRating(
            @PathVariable String token,
            @PathVariable String taskId,
            @Valid @RequestBody SubmitRatingRequest request,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalRatingAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        ratingService.submitRating(scope, taskId, request);
        return ResponseEntity.ok(ApiResponse.success(PortalRatingResponse.builder().success(true).build()));
    }

    @GetMapping("/api/v1/portal/share/{token}/requests")
    @Operation(summary = "Khách xem lại yêu cầu công việc đã gửi trong phạm vi link — mới nhất trước, tối đa 100, kèm trạng thái "
            + "NEW/REVIEWING/ACCEPTED/REJECTED, ghi chú từ chối và taskId khi đã được duyệt.")
    public ResponseEntity<ApiResponse<List<PortalRequestSummaryResponse>>> listClientRequests(
            @PathVariable String token,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalRequestListAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(clientTaskRequestService.listRequests(scope)));
    }

    @PostMapping("/api/v1/portal/share/{token}/requests")
    @Operation(summary = "F09 D1, msg#34-44: wizard gửi yêu cầu công việc mới — ghi ClientTaskRequest, KHÔNG chạm Task nào.")
    public ResponseEntity<ApiResponse<PortalClientRequestResponse>> submitClientRequest(
            @PathVariable String token,
            @Valid @RequestBody SubmitClientRequestRequest request,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        // msg#37 "rateLimit client-submit-request 20/h" — con số lấy nguyên văn diagram.
        if (!rateLimitService.isPortalRequestSubmitAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(clientTaskRequestService.submit(scope, request)));
    }

    // ============================================================ D3 — OTP notifyEmail*

    @PostMapping("/api/v1/portal/share/{token}/notify/request-pin")
    @Operation(summary = "F09 D3: xin mã xác minh email để đăng ký nhận thông báo.")
    public ResponseEntity<ApiResponse<Void>> requestNotifyPin(
            @PathVariable String token,
            @Valid @RequestBody RequestNotifyEmailRequest request,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        // HAI cửa sổ (email + IP), tính CẢ HAI rồi mới ||  — bài học F01-9, xem javadoc RateLimitService.
        boolean emailAllowed = rateLimitService.isPortalNotifyPinRequestAllowedByEmail(request.getEmail());
        boolean ipAllowed = rateLimitService.isPortalNotifyPinRequestAllowedByIp(ip);
        if (!emailAllowed || !ipAllowed) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        subscriptionService.requestNotifyPin(scope, request.getEmail());
        // 200 rỗng — không tiết lộ trạng thái đăng ký của email này, cùng lý lẽ forgotPassword của F01.
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/api/v1/portal/share/{token}/notify/verify-pin")
    @Operation(summary = "F09 D3: nhập mã xác minh email.")
    public ResponseEntity<ApiResponse<PortalNotifySubscriptionResponse>> verifyNotifyPin(
            @PathVariable String token,
            @Valid @RequestBody VerifyNotifyEmailRequest request,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalNotifyPinVerifyAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.verifyNotifyPin(scope, request.getCode())));
    }

    // Hai endpoint huỷ đăng ký KHÔNG có {token}: token 256-bit huỷ đăng ký đã tự xác định đúng một
    // ClientShareLink, khách bấm link trong hộp thư nhiều tháng sau không cần mang theo token portal —
    // cùng quyết định F08 D3. Vẫn nằm dưới /api/v1/portal/share/** nên đã sẵn public + miễn CSRF.

    @GetMapping("/api/v1/portal/share/notify/unsubscribe")
    @Operation(summary = "F09 D3: XEM TRƯỚC, không đổi gì. GET không có tác dụng phụ.")
    public ResponseEntity<ApiResponse<PortalUnsubscribePreviewResponse>> previewUnsubscribeNotify(
            @RequestParam String token,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isPortalNotifyUnsubscribeAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.previewUnsubscribe(token)));
    }

    @PostMapping("/api/v1/portal/share/notify/unsubscribe")
    @Operation(summary = "F09 D3: huỷ thật. Bấm lại link cũ lần nữa vẫn là 200.")
    public ResponseEntity<ApiResponse<PortalNotifySubscriptionResponse>> unsubscribeNotify(
            @Valid @RequestBody UnsubscribeNotifyEmailRequest request,
            HttpServletRequest httpRequest
    ) {
        if (!rateLimitService.isPortalNotifyUnsubscribeAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.unsubscribe(request.getToken())));
    }

    // ============================================================ E3 — tài liệu + zip

    @GetMapping("/api/v1/portal/share/{token}/documents")
    @Operation(summary = "F09 E3, getDocumentsViaToken: danh sách tài liệu (ReviewVersion READY) trong "
            + "phạm vi token. allowDownload=false ⇒ 404 đồng nhất, cùng canApprove.")
    public ResponseEntity<ApiResponse<List<PortalDocumentResponse>>> listDocuments(
            @PathVariable String token,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalDocumentListAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(documentService.listDocuments(scope)));
    }

    @GetMapping("/api/v1/portal/share/{token}/documents/download-links")
    @Operation(summary = "F09 E3, downloadDocumentsViaToken: presigned URL cho các versionId đã chọn — "
            + "browser tải thẳng từ R2, bytes không qua VPS. Id ngoài phạm vi âm thầm vắng mặt, không phải lỗi.")
    public ResponseEntity<ApiResponse<List<PortalDocumentLink>>> downloadLinks(
            @PathVariable String token,
            @RequestParam Set<String> versionIds,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest
    ) {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalDocumentListAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(documentService.presignDownloadLinks(scope, versionIds)));
    }

    /**
     * F09 E3, {@code DownloadZipRoute}: {@code +GET(token, folderId, assetIds)}. {@code folderId} của
     * diagram KHÔNG được port ở lượt này — cùng lý lẽ A12 (backlog {@code createTaskViaToken}): không
     * sequence nào vẽ cách nó phối hợp với {@code assetIds}, và đoán ngữ nghĩa cho một tham số không ai
     * kiểm chứng là đúng thứ §1.1 cấm. {@code assetIds} một mình là đủ nghĩa và đủ dùng.
     *
     * <p>Validate xong TRƯỚC khi ghi byte đầu tiên vào response ({@code resolveZipEntries}) — một khi
     * {@code ZipOutputStream} đã bắt đầu ghi thì không còn cách nào lùi lại thành lỗi JSON có cấu trúc.
     */
    @GetMapping("/api/v1/portal/share/{token}/documents/zip")
    @Operation(summary = "F09 E3, DownloadZipRoute: zip nhiều tài liệu. 429 khi vượt 12 lần/600s "
            + "(nguyên văn diagram) — đây là bề mặt TỐN TÀI NGUYÊN nhất của cả module.")
    public void downloadZip(
            @PathVariable String token,
            @RequestParam Set<String> assetIds,
            @RequestHeader(value = "X-Portal-Unlock-Token", required = false) String unlockToken,
            HttpServletRequest httpRequest,
            jakarta.servlet.http.HttpServletResponse httpResponse
    ) throws java.io.IOException {
        String ip = IpUtil.extractClientIp(httpRequest);
        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        if (!rateLimitService.isPortalDocumentZipAllowed(ip)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        List<PortalDocumentService.DocumentZipEntry> entries = documentService.resolveZipEntries(scope, assetIds);

        httpResponse.setContentType("application/zip");
        httpResponse.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"documents.zip\"");
        httpResponse.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        documentService.writeZip(entries, httpResponse.getOutputStream());
    }

    /**
     * Số hoá đơn đi thẳng vào header {@code Content-Disposition}, nên phải khử ký tự có thể bẻ header
     * (xuống dòng, dấu nháy). Đây là dữ liệu do nhân viên nhập, không phải hằng số — và một header
     * injection qua tên file là lỗi cũ nhưng vẫn sống.
     */
    private static String safeFilename(String invoiceNumber) {
        if (invoiceNumber == null || invoiceNumber.isBlank()) {
            return "invoice";
        }
        return invoiceNumber.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}
