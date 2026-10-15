package xyz.hustlytasker.auth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class RateLimitService {

    private final StringRedisTemplate redisTemplate;

    private static final int LOGIN_LIMIT_PER_MINUTE = 10;
    private static final int OTP_LIMIT_PER_MINUTE = 5;
    private static final int SIGNUP_IP_LIMIT_PER_HOUR = 5;
    private static final int SIGNUP_EMAIL_LIMIT_PER_HOUR = 3;
    private static final int PROFILE_CREATE_LIMIT_PER_HOUR = 10;
    // P8 D11 (Giai đoạn C) — SUY RA, diagram không vẽ con số nào cho changePassword.
    // Mối đe doạ không phải "đoán mật khẩu mới" mà là đoán **mật khẩu HIỆN TẠI**: người gọi đã có
    // session hợp lệ (máy mở khoá bỏ quên, session mượn), và đoán trúng mật khẩu hiện tại cho phép
    // họ đổi nó — bump sessionVersion + thu hồi session ⇒ khoá chính chủ ra khỏi mọi thiết bị.
    // Login có trần 10/phút; ở đây chọn 10/GIỜ vì đổi mật khẩu là thao tác hiếm (không ai đổi quá
    // 10 lần một giờ một cách chính đáng) nên trần chặt hơn hẳn mà không cản người dùng thật.
    private static final int PASSWORD_CHANGE_LIMIT_PER_HOUR = 10;
    private static final int WORKSPACE_CREATE_LIMIT_PER_HOUR = 20;
    private static final int INVITE_CALLER_LIMIT_PER_HOUR = 40;
    // OC B2 (OPEN_ITEMS N47-6) — SUY RA: tra username là thao tác tay (xem hồ sơ đồng nghiệp); 30/phút đủ cho người thật, chặn quét.
    private static final int USER_LOOKUP_LIMIT_PER_MINUTE = 30;
    private static final int INVITE_TARGET_LIMIT_PER_DAY = 5;
    private static final int MARKETPLACE_TOGGLE_LIMIT_PER_HOUR = 20;
    private static final int TASK_CLAIM_LIMIT_PER_HOUR = 60;
    private static final int REVIEW_UPLOAD_INITIATE_LIMIT_PER_HOUR = 100;
    private static final int REVIEW_COMMENT_ATTACHMENT_INITIATE_LIMIT_PER_HOUR = 100;
    private static final int GUEST_REACTION_LIMIT_PER_MINUTE = 30;
    private static final int GUEST_ATTACHMENT_INITIATE_LIMIT_PER_HOUR = 30;
    private static final int GUEST_DOWNLOAD_LIMIT_PER_MINUTE = 30;
    private static final int SHARE_UNLOCK_LIMIT_PER_MINUTE = 5;
    // OC B5 (OPEN_ITEMS Q1, Q-OC-5 = b, 2026-09-17): 5 là trần theo (link, IP); trần chung theo link và theo IP cùng 20 như portal.
    private static final int SHARE_UNLOCK_LINK_CAP_PER_MINUTE = 20;
    private static final int SHARE_UNLOCK_IP_LIMIT_PER_MINUTE = 20;
    private static final int GUEST_IDENTITY_LIMIT_PER_MINUTE = 10;
    private static final int SHARE_GATE_LIMIT_PER_MINUTE = 60;
    private static final int PORTAL_GATE_LIMIT_PER_MINUTE = 60;
    private static final int PORTAL_UNLOCK_LIMIT_PER_MINUTE = 5;
    private static final int PORTAL_UNLOCK_TOKEN_CAP_PER_MINUTE = 20;
    private static final int PORTAL_UNLOCK_IP_LIMIT_PER_MINUTE = 20;
    private static final int PORTAL_INVOICE_PDF_LIMIT = 10;
    private static final int PORTAL_INVOICE_PDF_WINDOW_SECONDS = 300;
    private static final int GUEST_COMMENT_LIMIT_PER_MINUTE = 10;
    private static final int GUEST_COMMENT_LIMIT_PER_HOUR = 60;
    private static final int GUEST_DECISION_LIMIT_PER_MINUTE = 5;
    private static final int SHARE_CONTENT_LIMIT_PER_MINUTE = 60;
    private static final int GUEST_PLAYBACK_LIMIT_PER_MINUTE = 30;
    private static final int GUEST_PIN_REQUEST_LIMIT_PER_HOUR = 5;
    private static final int GUEST_PIN_VERIFY_LIMIT_PER_MINUTE = 10;
    private static final int GUEST_UNSUBSCRIBE_LIMIT_PER_MINUTE = 20;
    private static final int PORTAL_DECISION_LIMIT_PER_MINUTE = 10;
    private static final int PORTAL_COMMENT_LIMIT_PER_MINUTE = 10;
    private static final int PORTAL_COMMENT_LIMIT_PER_HOUR = 60;
    private static final int PORTAL_REACTION_LIMIT_PER_MINUTE = 30;
    private static final int PORTAL_RATING_LIMIT_PER_HOUR = 20;
    private static final int PORTAL_REQUEST_SUBMIT_LIMIT_PER_HOUR = 20;
    private static final int PORTAL_NOTIFY_PIN_REQUEST_LIMIT_PER_HOUR = 5;
    private static final int PORTAL_NOTIFY_PIN_VERIFY_LIMIT_PER_MINUTE = 10;
    private static final int PORTAL_NOTIFY_UNSUBSCRIBE_LIMIT_PER_MINUTE = 20;
    // D3: ClientShareLink KHÔNG có cột đếm attempts (khác GuestEmailVerification.attempts của F08) —
    // §1.1 cấm bịa cột schema không có chỗ chứa. Redis đứng vào chỗ đó, cửa sổ khớp TTL của chính mã PIN
    // (ClientNotifySubscriptionServiceImpl.PIN_TTL_MINUTES) để một mã hết hạn cũng làm hết hạn luôn số
    // lần đã thử của nó, không cộng dồn sang mã kế tiếp.
    private static final int PORTAL_NOTIFY_PIN_MAX_ATTEMPTS = 5;
    private static final int PORTAL_NOTIFY_PIN_ATTEMPT_WINDOW_MINUTES = 10;
    private static final int PORTAL_DOCUMENT_LIST_LIMIT_PER_MINUTE = 60;
    private static final int PORTAL_REQUEST_LIST_LIMIT_PER_MINUTE = 60;
    private static final int PORTAL_DOCUMENT_ZIP_LIMIT = 12;
    private static final int PORTAL_DOCUMENT_ZIP_WINDOW_SECONDS = 600;
    // RV H7 (Q-RV-17): manifest tải thư mục của nhân viên — giữ 12 lượt / 600s của share-zip, theo người gọi + workspace.
    private static final int REVIEW_MANIFEST_LIMIT = 12;
    private static final int REVIEW_MANIFEST_WINDOW_SECONDS = 600;
    private static final int CLIENT_REQUEST_ACTION_LIMIT_PER_HOUR = 100;
    private static final int TASK_COMMENT_ACTION_LIMIT_PER_HOUR = 200;
    private static final int NOTIFICATION_UNSUBSCRIBE_LIMIT_PER_MINUTE = 20;
    private static final int PAYROLL_BONUS_CALCULATE_LIMIT_PER_HOUR = 20;
    private static final int PAYROLL_BONUS_REVERT_LIMIT_PER_HOUR = 20;
    private static final int PAYROLL_PAYMENT_ACTION_LIMIT_PER_HOUR = 100;
    private static final int PAYROLL_BONUS_CONFIG_UPDATE_LIMIT_PER_HOUR = 20;
    private static final int FINANCE_INVOICE_CREATE_LIMIT_PER_HOUR = 50;
    private static final int FINANCE_INVOICE_VOID_LIMIT_PER_HOUR = 30;
    private static final int FINANCE_PAYMENT_RECORD_LIMIT_PER_HOUR = 100;
    private static final int FINANCE_PAYMENT_DELETE_LIMIT_PER_HOUR = 30;
    private static final int FINANCE_BILLING_PROFILE_WRITE_LIMIT_PER_HOUR = 30;
    private static final int FINANCE_PDF_GENERATE_LIMIT = 10;
    private static final int FINANCE_PDF_GENERATE_WINDOW_SECONDS = 300;
    // F15 Giai đoạn B: chỉ mint stub cho 3 hành động CÓ sequence coverage (createClient/
    // createClientShareLink/revokeClientShareLink, D3) — 9 CrmActions còn lại chưa có limiter vì bản thân
    // hành động chưa được build (D3 "mỗi cái là một quyết định riêng"). Diagram không vẽ con số cho ba cái
    // này (khác msg#47) — cùng tiền lệ isClientRequestActionAllowed (F10)/isFinanceInvoiceCreateAllowed
    // (F14): hành động admin có tác dụng phụ thật vẫn cần trần dù diagram im lặng, key theo userId.
    private static final int CRM_CLIENT_CREATE_LIMIT_PER_HOUR = 30;
    private static final int CRM_SHARE_LINK_CREATE_LIMIT_PER_HOUR = 30;
    private static final int CRM_SHARE_LINK_REVOKE_LIMIT_PER_HOUR = 30;
    // F15 Giai đoạn G — D3 backlog (checklist Giai đoạn F): cùng trần 30/h/user với ba stub trên, cùng lý do
    // ("admin action needs a cap even when the diagram is silent").
    private static final int CRM_CLIENT_DELETE_LIMIT_PER_HOUR = 30;
    private static final int CRM_CLIENT_RESTORE_LIMIT_PER_HOUR = 30;
    private static final int CRM_CLIENT_PERMANENT_DELETE_LIMIT_PER_HOUR = 30;
    // Drag-and-drop (2026-09-08) — cùng trần 30/h/user, cùng lý do các stub CRM_CLIENT_* ở trên.
    private static final int CRM_CLIENT_MOVE_LIMIT_PER_HOUR = 30;
    // Higher than the others: one reorder call can legitimately fire per drag a user makes while
    // organizing a long list in one sitting, not just once per "action" the way delete/restore are.
    private static final int CRM_CLIENT_REORDER_LIMIT_PER_HOUR = 120;
    // Client rename (2026-09-09) — cùng trần 30/h/user, cùng lý do các stub CRM_CLIENT_* ở trên.
    private static final int CRM_CLIENT_RENAME_LIMIT_PER_HOUR = 30;
    // Video review R3 (V01): the Brief autosaves after each short pause in typing, so it cannot share rename's 30/h. The
    // revision check (1616) already stops a runaway client from overwriting anything; this only caps raw volume.
    private static final int PROJECT_BRIEF_SAVE_LIMIT_PER_HOUR = 1200;
    // W5-C (2026-10-04) — client contact directory writes: an agency setting up its client list adds dozens in one sitting.
    private static final int CLIENT_CONTACT_WRITE_LIMIT_PER_HOUR = 120;
    // W5-C — invites send messages to people outside the agency (email / WhatsApp / Slack): a tighter, separate cap.
    private static final int CLIENT_INVITE_WRITE_LIMIT_PER_HOUR = 60;
    // msg#47 — "limitDb share-token 2000 req/60s theo tokenHash". §0 checklist gap: lớp thứ HAI ngoài
    // isPortalGateAllowed (per-IP) đã có sẵn — chưa được gọi ở ClientShareLinkAuthServiceImpl (Giai đoạn C
    // của F15 nối dây), nhưng method cần tồn tại trước để không chặn việc đó.
    private static final int PORTAL_SHARE_TOKEN_LIMIT_PER_MINUTE = 2000;
    // P4 B6 — xem javadoc isPresenceHeartbeatAllowed cho lý lẽ của con số 30 (nhịp thật là 2/phút
    // MỖI TAB, nên trần phải chừa chỗ cho nhiều tab mà vẫn chặn được vòng lặp hỏng).
    private static final int PRESENCE_HEARTBEAT_LIMIT_PER_MINUTE = 30;
    // P4 Giai đoạn C6 — cooldown làm mới bảng vàng, con số lấy nguyên văn từ hệ cũ
    // (RefreshLeaderboardButton: 30 giây phía client). Xem javadoc isLeaderboardRefreshAllowed.
    private static final int LEADERBOARD_REFRESH_COOLDOWN_SECONDS = 30;
    // P4 F4 — trần của POST /api/v1/analytics/events, đếm theo SỐ SỰ KIỆN chứ không theo số request.
    // Xem javadoc isEventTrackingAllowed cho lý lẽ của con số 600.
    private static final int EVENT_TRACKING_LIMIT_PER_MINUTE = 600;
    // P2 Giai đoạn C — "limitDb 10 per 60s" lấy nguyên văn từ diagram. Con số nhỏ là ĐÚNG ở đây:
    // mỗi lượt quét gọi API bên thứ ba đệ quy rồi tạo một lô task, tức nó tiêu tài nguyên của cả
    // ta lẫn provider — khác hẳn heartbeat (30/phút) vốn chỉ ghi một dòng.
    private static final int CLOUD_SCAN_LIMIT_PER_MINUTE = 10;
    private static final int INTEGRATION_CONNECT_LIMIT_PER_MINUTE = 5;
    // P1 MỤC 4 (PROMPT_P_REMAINING.md, chốt 2026-09-08) — Giai đoạn D của checklist P1 vẫn `[ ]` thật,
    // không diagram nào vẽ con số. Một bucket DÙNG CHUNG cho cả 5 endpoint ghi của module
    // (saveMyDailyAvailability, upsertScheduleRule, deleteScheduleRule, createBatchScheduleExceptions,
    // deleteScheduleException) — cùng khuôn isFinanceBillingProfileWriteAllowed/isTaskCommentActionAllowed:
    // các thao tác này rẻ như nhau (một upsert/delete đơn dòng, hoặc một lô đã bị chặn trần riêng ở
    // @Size(max=50) trên DTO), không có lý do sản phẩm để tách trần theo từng endpoint. Key theo
    // userId — đây là lịch của CHÍNH người gọi, không phải hành động admin lên tài nguyên người khác.
    private static final int AVAILABILITY_WRITE_LIMIT_PER_HOUR = 60;
    // P5 MỤC 5 (PROMPT_P_REMAINING.md, chốt 2026-09-08) — Giai đoạn D của checklist P5 chưa từng có
    // trần trên /impersonate; RateLimitService đã sẵn khuôn. Key theo NGƯỜI GỌI (impersonatorId, đọc
    // trước cả guard ADMIN trong AuthServiceImpl.impersonate) — cùng lý lẽ isLoginIpAllowed/
    // isPasswordChangeAllowed: trần phải chặn được TRƯỚC KHI biết caller có quyền hay không, nếu
    // không một USER thường spam endpoint này vẫn tiêu được hạn mức của chính nó vô hạn. 20/giờ —
    // cùng tầm với các hành động admin có tác dụng phụ thật khác (isCrmClientCreateAllowed,
    // isPayrollBonusCalculateAllowed): đóng vai là thao tác hiếm, không ai cần làm quá vài lần/giờ.
    private static final int IMPERSONATE_LIMIT_PER_HOUR = 20;
    // F17 (2026-09-09): checkout/đổi gói 10/giờ mỗi user (mỗi lượt tạo một PENDING + gọi cổng); nhập code 5/giờ
    // (BILLING_CODE_INVALID là một mã chung nên đây là hàng rào chống dò code); ghi của ADMIN billing 60/giờ.
    private static final int BILLING_CHECKOUT_LIMIT_PER_HOUR = 10;
    private static final int BILLING_REDEEM_LIMIT_PER_HOUR = 5;
    private static final int BILLING_ADMIN_WRITE_LIMIT_PER_HOUR = 60;
    // AF E2 (2026-09-14): ghi của quản trị user hệ thống (khoá/mở khoá/gửi OTP hộ) — cùng tầm trần ghi admin billing, key riêng.
    private static final int SYSTEM_ADMIN_WRITE_LIMIT_PER_HOUR = 60;

    public boolean isLoginIpAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:login:" + ipAddress, LOGIN_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F01-9: tách theo namespace riêng, đúng pattern signup:ip / signup:email ở dưới — trước
    // đây email và IP dùng chung 1 prefix "ratelimit:otp:", 2 loại định danh khác hẳn nhau
    // chia chung 1 không gian key (lệch chuẩn nội bộ so với chính các method khác trong class này).
    public boolean isOtpRequestAllowedByEmail(String email) {
        return checkRateLimit("ratelimit:otp:email:" + email, OTP_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isOtpRequestAllowedByIp(String ipAddress) {
        return checkRateLimit("ratelimit:otp:ip:" + ipAddress, OTP_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isSignupIpAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:signup:ip:" + ipAddress, SIGNUP_IP_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isSignupEmailAllowed(String email) {
        return checkRateLimit("ratelimit:signup:email:" + email, SIGNUP_EMAIL_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isProfileCreateAllowed(String userId) {
        return checkRateLimit("ratelimit:profile:create:" + userId, PROFILE_CREATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    /**
     * P8 C7 — trần cho {@code POST /api/v1/users/me/password}, đếm theo NGƯỜI GỌI.
     *
     * <p>Đếm theo {@code userId} chứ không theo IP là có chủ đích: người gọi đã xác thực, nên
     * {@code userId} là trục định danh chắc chắn hơn IP (đổi IP không thoát được trần, và một văn
     * phòng NAT chung IP không làm phiền nhau). Cùng khuôn {@code isProfileCreateAllowed}.
     *
     * <p>⚠️ Bộ đếm tăng cho MỌI lượt gọi, kể cả lượt sai mật khẩu hiện tại — đó chính là điều làm nó
     * chặn được dò mật khẩu. Đừng "sửa" thành chỉ đếm lượt thành công.
     */
    public boolean isPasswordChangeAllowed(String userId) {
        return checkRateLimit("ratelimit:password:change:" + userId, PASSWORD_CHANGE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isWorkspaceCreateAllowed(String userId) {
        return checkRateLimit("ratelimit:workspace:create:" + userId, WORKSPACE_CREATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    /** OC B2 — {@code GET /api/v1/users/{username}}, key theo NGƯỜI GỌI (endpoint đòi đăng nhập). */
    public boolean isUserLookupAllowed(String callerUserId) {
        return checkRateLimit("ratelimit:user:lookup:" + callerUserId, USER_LOOKUP_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F03 B2 bước 4: chống 1 caller (ADMIN của bất kỳ workspace nào) spam gửi lời mời.
    public boolean isInviteCallerAllowed(String userId) {
        return checkRateLimit("ratelimit:invite:caller:" + userId, INVITE_CALLER_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F03 B2 bước 6: chống 1 người bị mời liên tục vào cùng 1 workspace (spam target).
    public boolean isInviteTargetAllowed(String workspaceId, String targetUserId) {
        return checkRateLimit("ratelimit:invite:target:" + workspaceId + ":" + targetUserId,
                INVITE_TARGET_LIMIT_PER_DAY, Duration.ofDays(1));
    }

    // F04 B6: Rate limit tạo task (cả đơn lẻ và batch).
    public boolean isTaskCreateAllowed(String userId) {
        return isTaskCreateAllowed(userId, 1);
    }

    public boolean isTaskCreateAllowed(String userId, int count) {
        // Tối đa 200 task/giờ/user
        return checkRateLimit("ratelimit:task:create:" + userId, count, 200, Duration.ofHours(1));
    }

    // AF F1 (D-AF-25): mỗi lượt bulk ghi tới 200 task (kèm thông báo/thư ở bulk assign). 30 lượt/phút/user = trần trên 6 000 lần ghi
    // mỗi phút cho một tài khoản — rộng cho thao tác tay trên bảng task, chật với script vòng lặp.
    public boolean isTaskBulkActionAllowed(String userId) {
        return checkRateLimit("ratelimit:task:bulk:" + userId, 30, Duration.ofMinutes(1));
    }

    // AF G2/G4 (D-AF-28): ghi bảng giá / mẫu giá là thao tác cấu hình tay, mỗi lượt một hàng — 60 lượt/phút/user chặn script vòng lặp
    // mà không chạm người thật đang sửa vài rule.
    public boolean isPricingWriteAllowed(String userId) {
        return checkRateLimit("ratelimit:pricing:write:" + userId, 60, Duration.ofMinutes(1));
    }

    // BG7 C (D-BG7-12): mọi request tới /api/mcp của MỘT token, kể cả initialize/tools/list. Trần theo token chứ không theo
    // user để một AI chạy vòng lặp chỉ tự khoá chính kết nối của nó; limit riêng của từng service (tạo task, bulk…) vẫn áp.
    public boolean isMcpCallAllowed(String tokenId, int limitPerMinute) {
        return checkRateLimit("ratelimit:mcp:token:" + tokenId, limitPerMinute, Duration.ofMinutes(1));
    }

    // BG7 E (D-BG7-12): lượt gọi tool GHI qua /api/mcp — theo USER, gộp mọi token của người đó (tạo thêm token không nới được trần).
    public boolean isMcpWriteAllowed(String userId, int limitPerMinute) {
        return checkRateLimit("ratelimit:mcp:write:user:" + userId, limitPerMinute, Duration.ofMinutes(1));
    }

    // F05 A7/B2: chống admin bật/tắt phiên chợ liên tục (spam cả team), key theo workspaceId chứ
    // không theo userId — trần áp cho cả workspace, không phải cho riêng 1 admin.
    public boolean isMarketplaceToggleAllowed(String workspaceId) {
        return checkRateLimit("ratelimit:workspace:marketplace-toggle:" + workspaceId,
                MARKETPLACE_TOGGLE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F05 A7: chống 1 editor script spam claim để giành task trên phiên chợ — key theo userId (khác
    // toggle ở trên vốn key theo workspaceId), namespace riêng "ratelimit:task:claim:" theo đúng bài
    // học F01-9 (không dùng chung prefix cho 2 loại định danh khác nhau).
    public boolean isTaskClaimAllowed(String userId) {
        return checkRateLimit("ratelimit:task:claim:" + userId, TASK_CLAIM_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F06 C1/C2: mỗi lần initiate tạo ReviewAsset + ReviewVersion + UploadSession và ký N presigned
    // URL, nên spam initiate là cách rẻ nhất để rác hoá DB và mở hàng loạt multipart treo trên R2 (mỗi
    // cái tính tiền lưu trữ cho tới khi janitor dọn). Diagram F06 KHÔNG có rate limit nào — đó là
    // khoảng trống của diagram (nó mô tả hệ Next.js), không phải quyết định bỏ qua.
    // 100/giờ/user: rộng rãi cho một buổi làm việc thật (kéo-thả cả folder), chật với script.
    public boolean isReviewUploadInitiateAllowed(String userId) {
        return checkRateLimit("ratelimit:review:upload-initiate:" + userId,
                REVIEW_UPLOAD_INITIATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // RV D6 (2026-09-11): presign PUT cho ảnh đính kèm comment — cùng lý lẽ và cùng con số với upload-initiate ở trên
    // (mỗi lượt là một object có thể nằm lại trên R2 tới khi janitor dọn), nhưng bucket RIÊNG: một buổi kéo-thả cả
    // folder video không được ăn hết ô của người đang chèn ảnh vào comment, và ngược lại.
    public boolean isCommentAttachmentInitiateAllowed(String userId) {
        return checkRateLimit("ratelimit:review:comment-attachment-initiate:" + userId,
                REVIEW_COMMENT_ATTACHMENT_INITIATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // RV E2/E3 (2026-09-11): ba đường mới của khách trên /r/. Key theo IP — cùng lý lẽ isGuestCommentPerMinuteAllowed
    // (slug là đòn bẩy khoá-chéo, guestSessionId thì khách tự tạo vô hạn). Reaction cùng con số với isPortalReactionAllowed
    // (một INSERT ON CONFLICT rẻ); initiate ảnh chặt hơn nhân viên (30 vs 100/giờ) vì khách không có tài khoản để truy;
    // download 30/phút — mỗi lượt là một URL ký, không phải byte qua VPS, nên trần này chống dò chứ không chống tải.
    public boolean isGuestReactionAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-reaction:ip:" + ipAddress,
                GUEST_REACTION_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isGuestAttachmentInitiateAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-attachment-initiate:ip:" + ipAddress,
                GUEST_ATTACHMENT_INITIATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isGuestDownloadAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-download:ip:" + ipAddress,
                GUEST_DOWNLOAD_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F08 B3 msg#11: "limitDb 5/60s failClosed" trên POST .../unlock.
    //
    // KEY THEO **SLUG**, KHÔNG PHẢI shareLinkId — tham số tên `slug` là cố ý, đừng "sửa" thành id.
    // Lúc kiểm tra rate limit ta CHƯA tra share ra khỏi DB (tra trước = tự tay cho kẻ brute-force một
    // câu SELECT miễn phí trên mỗi lần thử), nên slug là thứ duy nhất có trong tay. Slug và id là 1:1
    // nên hiệu lực chống brute-force y hệt.
    //
    // Bản đầu (2026-08-25) đặt tên tham số là `shareLinkId` và javadoc cũng ghi vậy, trong khi caller
    // duy nhất truyền slug — hai câu comment trong repo nói ngược nhau về cùng một key (F08-1, vòng
    // review 5). Nguy hiểm thật sự không nằm ở chữ nghĩa: caller thứ hai của Giai đoạn C đọc chữ ký,
    // có sẵn `share` trong tay, truyền share.getId() một cách hoàn toàn hợp lý — và mở một bucket THỨ
    // HAI cho cùng một link, tức nới guard chống brute-force mật khẩu từ 5 lên 10 lần/phút mà không ai
    // sửa một dòng logic nào. Tiền tố key mang luôn chữ "slug" để một lần truyền nhầm lộ ra ngay khi
    // đọc Redis, chứ không phải sau khi ai đó đọc lại javadoc này.
    //
    // failClosed đã là hành vi MẶC ĐỊNH của checkRateLimit (catch Exception → false) — không cần logic riêng.
    //
    // OC B5 (OPEN_ITEMS Q1, Q-OC-5 = b, 2026-09-17) — BA bucket, kiểm theo thứ tự và DỪNG ở bucket đầu tiên từ chối (`&&`):
    //   1. theo IP 20/phút — một IP quét nhiều link chạm trần trước;
    //   2. theo (slug, IP) 5/phút — con số msg#11 giờ áp cho từng người gửi, nên ai cầm link đốt 5 lượt sai CHỈ khoá chính họ;
    //   3. trần CHUNG theo slug 20/phút — vẫn chặn đoán phân tán (≥4 IP mới khoá được khách thật; trước đây 1 IP là đủ).
    // Short-circuit là cố ý: lượt đã bị bucket 2 chặn không được ăn vào trần chung của bucket 3, nếu không một IP gửi dồn
    // vẫn đốt hết trần của link. Giá phải trả: trần đoán mật khẩu từ 5 lên 20/phút cho kẻ có ≥4 IP (chủ dự án chấp nhận).
    public boolean isShareUnlockAllowed(String slug, String ipAddress) {
        Duration minute = Duration.ofMinutes(1);
        return checkRateLimit("ratelimit:review:share-unlock:ip:" + ipAddress, SHARE_UNLOCK_IP_LIMIT_PER_MINUTE, minute)
                && checkRateLimit("ratelimit:review:share-unlock:slug-ip:" + slug + ":" + ipAddress, SHARE_UNLOCK_LIMIT_PER_MINUTE, minute)
                && checkRateLimit("ratelimit:review:share-unlock:slug:" + slug, SHARE_UNLOCK_LINK_CAP_PER_MINUTE, minute);
    }

    // F08 B4: diagram không ghi rõ limiter cho POST .../identity riêng (chỉ có ở comments, C1) nhưng
    // đây vẫn là một endpoint tạo row ẩn danh — key theo IP, đúng khuôn isSignupIpAllowed.
    public boolean isGuestIdentityAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-identity:" + ipAddress, GUEST_IDENTITY_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F08-4 (vòng review 5): GET .../gate là endpoint guest DUY NHẤT không có limiter — và cũng là cái
    // duy nhất GHI DB mỗi lần gọi thành công (đếm view, #16). Nó nằm trong publicPaths nên không có
    // filter nào chắn phía trước, và slug vốn được phát công khai cho khách; bất kỳ ai có slug đều
    // bơm được lượt ghi vô hạn vào ShareLink và thổi phồng con số chủ workspace nhìn thấy.
    //
    // Diagram F08 không quy định limiter cho /gate (chỉ có #11 cho unlock) — nhưng B4 đã tạo tiền lệ
    // đúng dạng này: thêm limiter cho endpoint mà diagram không nhắc, vì nó vẫn ghi DB ẩn danh.
    // 60/phút/IP KHÔNG đổi hành vi người dùng thật (không ai mở một trang 60 lần/phút) nên không vướng
    // quy tắc di trú §1.1 — đó là điều kiện để thêm nó mà không cần quyết định sản phẩm.
    public boolean isShareGateAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:share-gate:" + ipAddress, SHARE_GATE_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F09 B5 (msg#3 "limitDb per IP"): cổng của client portal. Bucket RIÊNG khỏi share-gate của F08 —
    // hai không gian token khác nhau, và dùng chung bucket sẽ khiến một khách mở cả /r/{slug} lẫn
    // /share/{token} tự ăn mòn hạn mức của chính mình.
    //
    // KEY THEO IP, không theo token: key theo token biến limiter thành đòn bẩy khoá-chéo (ai biết token
    // là khoá được đúng khách hàng đó ra khỏi portal của họ) — cùng cái bẫy F08-4 đã tránh cho /gate.
    //
    // ⚠️ Vượt trần ở đây trả PORTAL_LINK_UNAVAILABLE (404), KHÔNG phải 429: diagram F09 xếp
    // `rate-limited` vào đúng nhánh "uniform failure" với token sai/revoked/hết hạn (msg#4-5). Đây là
    // chỗ F09 lệch khỏi F08 B3 (vốn trả 429 cho /unlock) một cách có chủ đích — xem javadoc
    // ClientShareLinkAuthService.resolveShareToken. Cụm 5 (PDF hoá đơn, msg#48) thì ngược lại, vẫn 429.
    public boolean isPortalGateAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:gate:" + ipAddress, PORTAL_GATE_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // H7 (2026-09-03) — POST /api/v1/portal/share/{token}/unlock. Cùng 5/60s với F08 B3's msg#11:
    // đây là brute-force mật khẩu, cùng loại tấn công, không có lý do gì cho một con số khác.
    //
    // KEY THEO **tokenHash**, không theo token thô: token thô không bao giờ được rời khỏi URL của khách
    // vào một chỗ khác (đó là cả lý do PortalTokenHasher tồn tại), và một khoá Redis mang token thô là
    // đúng "chỗ khác" đó. Băm trước rồi mới làm khoá — caller đã cầm sẵn hash vì nó vừa tra link ra.
    //
    // ⚠️ Vượt trần trả **429**, KHÔNG phải 404 như isPortalGateAllowed ngay trên. Cùng lý lẽ đã cho
    // isPortalInvoicePdfAllowed lệch khỏi cổng: tới được đây nghĩa là token ĐÃ hợp lệ, nên không còn gì
    // để giấu — và im lặng 404 với người đang gõ mật khẩu thì họ chỉ gõ tiếp, đúng thứ ta muốn chặn.
    //
    // OC B5 (OPEN_ITEMS Q1, Q-OC-5 = b, 2026-09-17): bucket theo token một mình là đòn khoá-chéo mà khối comment dưới mô tả —
    // bucket IP bên cạnh KHÔNG cứu được khách vì kẻ kia vẫn đốt hết 5 lượt của token. Nay 5/phút theo (token, IP) rồi mới tới
    // trần chung 20/phút theo token, dừng ở bucket đầu tiên từ chối (cùng lý lẽ isShareUnlockAllowed).
    public boolean isPortalUnlockAllowed(String tokenHash, String ipAddress) {
        Duration minute = Duration.ofMinutes(1);
        return checkRateLimit("ratelimit:portal:unlock:token-ip:" + tokenHash + ":" + ipAddress, PORTAL_UNLOCK_LIMIT_PER_MINUTE, minute)
                && checkRateLimit("ratelimit:portal:unlock:token:" + tokenHash, PORTAL_UNLOCK_TOKEN_CAP_PER_MINUTE, minute);
    }

    /*
     * Bucket THỨ HAI cho cùng endpoint, theo IP — đây là **Q1** của OPEN_ITEMS §4, hiện thực đúng cách
     * giảm nhẹ mà mục đó đề xuất, ở đường mới thay vì đợi ai đó vá đường cũ.
     *
     * Vấn đề Q1 nêu: một limiter chỉ khoá theo tài nguyên là cần gạt DoS — ai biết token cũng đốt được
     * 5 lượt/phút và khoá đúng khách hàng thật ra ngoài cổng của họ. Giữ nguyên bucket theo token (nó
     * là thứ duy nhất chặn được brute-force phân tán) và thêm một bucket theo IP bên cạnh, KHÔNG thay
     * thế: một kẻ tấn công từ một IP chạm trần IP trước khi kịp đốt hết hạn mức của nhiều link, còn
     * khách thật ở IP khác không bị ảnh hưởng bởi hạn mức mà kẻ kia đã tiêu.
     *
     * 20/phút rộng hơn hẳn 5: một văn phòng chung NAT có thể có vài người cùng mở portal, và bucket
     * này chỉ để chặn quét diện rộng chứ không phải để đoán mật khẩu — việc đó bucket theo token lo.
     */
    public boolean isPortalUnlockIpAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:unlock:ip:" + ipAddress,
                PORTAL_UNLOCK_IP_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F09 cụm 5 (msg#48): "limitDb share-invoice-pdf 10/300s". Con số lấy nguyên văn từ diagram — chặt hơn
    // hẳn /gate vì mỗi lần trượt vào nhánh render là một lượt dựng PDF, đắt hơn một lượt đọc DB nhiều bậc.
    //
    // ⚠️ KHÁC /gate một cách có chủ đích: vượt trần Ở ĐÂY trả **429 kèm Retry-After**, không phải 404.
    // msg#48 vẽ đúng như vậy, và lý do đứng vững: tới được endpoint này nghĩa là token ĐÃ qua cổng, nên
    // không còn gì để giấu — 429 chỉ nói "chậm lại", không tiết lộ hoá đơn nào tồn tại. Ngược lại ở
    // /gate, một mã riêng cho rate-limit sẽ phân biệt được với token bịa. Hai hành vi khác nhau trên
    // cùng một feature, cả hai đều theo diagram.
    public boolean isPortalInvoicePdfAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:invoice-pdf:" + ipAddress,
                PORTAL_INVOICE_PDF_LIMIT, Duration.ofSeconds(PORTAL_INVOICE_PDF_WINDOW_SECONDS));
    }

    // F08 C1 msg#19: "limitDb 10/60s AND 60/3600s" — HAI cửa sổ, cả hai đều phải qua, nên là hai
    // method riêng chứ không phải một. Gộp lại thành một lời gọi sẽ chỉ tăng được MỘT trong hai bộ
    // đếm và cửa sổ còn lại không bao giờ chạm trần.
    //
    // KEY THEO **IP**, không theo slug và cũng không theo guestSessionId, vì cả hai đều sai theo hai
    // hướng ngược nhau: key theo slug biến limiter thành đòn bẩy khoá-chéo (một kẻ phá đám bơm 10
    // comment/phút là mọi khách thật của cùng link đó im tiếng — đúng cái bẫy F08-4 đã tránh cho
    // /gate), còn key theo guestSessionId thì vô dụng vì khách tự tạo session mới không giới hạn
    // bằng POST /identity. IP là thứ duy nhất kẻ spam phải trả giá để đổi. Đúng khuôn
    // isGuestIdentityAllowed/isShareGateAllowed.
    public boolean isGuestCommentPerMinuteAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-comment:min:ip:" + ipAddress,
                GUEST_COMMENT_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isGuestCommentPerHourAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-comment:hour:ip:" + ipAddress,
                GUEST_COMMENT_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F08 C3 msg#31: "limitDb r:decision 5/60s". Cùng lý lẽ key-theo-IP như trên.
    public boolean isGuestDecisionAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-decision:ip:" + ipAddress,
                GUEST_DECISION_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F08 B6/E1: hai endpoint đọc của khách, cùng lý lẽ với isShareGateAllowed (endpoint ẩn danh,
    // không filter nào chắn trước, slug vốn được phát công khai). Key theo IP, KHÔNG theo slug —
    // key theo slug biến limiter thành đòn bẩy khoá-chéo cho mọi khách thật của cùng một link.
    //
    // BUCKET RIÊNG, không dùng chung với /gate: một lần mở trang gọi cả /gate lẫn /content, nên gộp
    // chung sẽ âm thầm hạ trần thực tế của mỗi cái xuống một nửa.
    public boolean isShareContentAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:share-content:ip:" + ipAddress,
                SHARE_CONTENT_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // Vé xem có TTL riêng (app.review.mux.playback-token-ttl-minutes, mặc định 120') nên một khách
    // xem bình thường xin vé vài lần mỗi giờ, không phải mỗi phút. 30/phút vẫn rộng cho việc tua/
    // reload thật, chật với script đi gom vé hàng loạt cho cả board.
    public boolean isGuestPlaybackAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-playback:ip:" + ipAddress,
                GUEST_PLAYBACK_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F08 D2 — xin mã PIN. HAI khoá, và cả hai đều cần thiết vì chúng chặn hai kiểu lạm dụng khác
    // nhau: khoá theo EMAIL chặn việc dùng hệ thống của ta làm máy dội thư vào một hộp thư nạn nhân
    // (đổi IP là xong nếu chỉ có khoá IP), khoá theo IP chặn một máy quét bơm mã tới hàng loạt địa
    // chỉ khác nhau (đổi email là xong nếu chỉ có khoá email).
    //
    // Caller PHẢI tính cả hai vế RỒI mới || — xem F01-9 ở isOtpRequestAllowedByEmail: short-circuit
    // làm bộ đếm của vế thứ hai không bao giờ tăng, và trần thực tế của nó cao hơn con số ghi ở đây.
    public boolean isGuestPinRequestAllowedByEmail(String email) {
        return checkRateLimit("ratelimit:review:guest-pin-request:email:" + email,
                GUEST_PIN_REQUEST_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isGuestPinRequestAllowedByIp(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-pin-request:ip:" + ipAddress,
                GUEST_PIN_REQUEST_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F08 D2 — nhập mã. Đây là hàng phòng thủ THỨ HAI, không phải hàng đầu: thứ chặn vét cạn 6 chữ số
    // là cap `attempts` trên chính hàng GuestEmailVerification (5 lần rồi mã chết). Limiter này chặn
    // kiểu tấn công mà cap kia không thấy — xin mã mới rồi đoán 5 lần, lặp lại mãi.
    public boolean isGuestPinVerifyAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-pin-verify:ip:" + ipAddress,
                GUEST_PIN_VERIFY_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F08 D3 — token huỷ đăng ký là 256-bit ngẫu nhiên nên không có gì để dò; limiter ở đây chỉ để
    // một endpoint công khai không có filter nào chắn trước khỏi bị dùng làm chỗ đốt tài nguyên DB.
    public boolean isGuestUnsubscribeAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:review:guest-unsubscribe:ip:" + ipAddress,
                GUEST_UNSUBSCRIBE_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F09 Giai đoạn C — cụm 2/3 (duyệt / yêu cầu sửa). Diagram không vẽ limiter riêng cho hai
    // endpoint này (chỉ #3/#37/#48 nêu con số tường minh) — cùng tiền lệ isShareGateAllowed của F08:
    // endpoint ghi DB ẩn danh mà diagram im lặng vẫn cần một limiter, không phải "diagram không nói
    // thì bỏ qua". Key theo IP, không theo taskId hay token — lý do y hệt isGuestDecisionAllowed.
    public boolean isPortalDecisionAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:decision:ip:" + ipAddress,
                PORTAL_DECISION_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // C5 — bình luận/reaction cấp Task. Cùng hình dạng hai cửa sổ với isGuestCommentPerMinuteAllowed/
    // PerHourAllowed của F08 (một cửa sổ ngắn chặn spam-click, một cửa sổ dài chặn script bền bỉ).
    public boolean isPortalCommentPerMinuteAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:comment:min:ip:" + ipAddress,
                PORTAL_COMMENT_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isPortalCommentPerHourAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:comment:hour:ip:" + ipAddress,
                PORTAL_COMMENT_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isPortalReactionAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:reaction:ip:" + ipAddress,
                PORTAL_REACTION_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // D2 — chấm sao là one-shot per task (UNIQUE), nhưng limiter vẫn cần: token có thể chạm hàng chục
    // task khác nhau trong phạm vi của nó, mỗi task chấm được đúng 1 lần không có nghĩa là không giới
    // hạn được số LẦN GỌI endpoint.
    public boolean isPortalRatingAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:rating:ip:" + ipAddress,
                PORTAL_RATING_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // D1, msg#37 "rateLimit client-submit-request 20/h" — con số lấy nguyên văn diagram. Key theo IP,
    // đúng khuôn mọi limiter khác của module này (portal:gate, portal:invoice-pdf) chứ không theo
    // token: key theo token sẽ là đòn bẩy khoá-chéo, đúng cái bẫy F08-4 đã tránh cho /gate.
    public boolean isPortalRequestSubmitAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:request-submit:ip:" + ipAddress,
                PORTAL_REQUEST_SUBMIT_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // Trang "Requests" của portal — đọc DB ẩn danh nên vẫn cần limiter, cùng tiền lệ và cùng con số với
    // isPortalDocumentListAllowed. Key theo IP, không theo token (cùng lý do request-submit ở trên).
    public boolean isPortalRequestListAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:request-list:ip:" + ipAddress,
                PORTAL_REQUEST_LIST_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // D3 — OTP notifyEmail*, cùng hình dạng hai khoá (email + IP) với isGuestPinRequestAllowedByEmail/
    // ByIp của F08 D2 và cùng lý lẽ: khoá email chặn dội thư vào nạn nhân, khoá IP chặn quét hàng loạt.
    public boolean isPortalNotifyPinRequestAllowedByEmail(String email) {
        return checkRateLimit("ratelimit:portal:notify-pin-request:email:" + email,
                PORTAL_NOTIFY_PIN_REQUEST_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isPortalNotifyPinRequestAllowedByIp(String ipAddress) {
        return checkRateLimit("ratelimit:portal:notify-pin-request:ip:" + ipAddress,
                PORTAL_NOTIFY_PIN_REQUEST_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isPortalNotifyPinVerifyAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:notify-pin-verify:ip:" + ipAddress,
                PORTAL_NOTIFY_PIN_VERIFY_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isPortalNotifyUnsubscribeAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:notify-unsubscribe:ip:" + ipAddress,
                PORTAL_NOTIFY_UNSUBSCRIBE_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // D3 — thay cho cột attempts không tồn tại (xem hằng số ở trên). Key theo shareLinkId, KHÔNG theo
    // IP: mỗi ClientShareLink chỉ có đúng một mã đang sống tại một thời điểm (notifyEmailCodeHash là
    // scalar, không phải danh sách), nên trần "5 lần" phải gắn với CHÍNH cái mã đó, không phải với người
    // gọi — nếu không, đổi IP là có thêm 5 lần đoán mới cho cùng một mã.
    public boolean isPortalNotifyPinAttemptAllowed(String shareLinkId) {
        return checkRateLimit("ratelimit:portal:notify-pin-attempt:" + shareLinkId,
                PORTAL_NOTIFY_PIN_MAX_ATTEMPTS, Duration.ofMinutes(PORTAL_NOTIFY_PIN_ATTEMPT_WINDOW_MINUTES));
    }

    /**
     * OC A3 (OPEN_ITEMS N47-3) — ĐỌC bộ đếm của {@link #isPortalNotifyPinAttemptAllowed}, không tăng. Bộ đếm chỉ tăng ở
     * nhánh sai mã, nên nếu chỉ kiểm ở đó thì mã ĐÚNG sau khi đã chạm trần vẫn qua — trần không chặn được việc đoán trúng.
     * Caller gọi hàm này TRƯỚC khi so hash. Redis lỗi ⇒ {@code true} (fail closed, cùng {@link #checkRateLimit}).
     */
    public boolean isPortalNotifyPinAttemptsExhausted(String shareLinkId) {
        String key = "ratelimit:portal:notify-pin-attempt:" + shareLinkId;
        try {
            String raw = redisTemplate.opsForValue().get(key);
            return raw != null && Long.parseLong(raw) >= PORTAL_NOTIFY_PIN_MAX_ATTEMPTS;
        } catch (Exception e) {
            log.error("Redis error reading rate limit for key: {}", key, e);
            return true;
        }
    }

    // E3 — liệt kê tài liệu / xin link tải. Diagram không vẽ số cho hai method này (không có sequence
    // coverage cho ShareDocumentActions) — cùng tiền lệ isShareGateAllowed của F08: endpoint đọc DB ẩn
    // danh vẫn cần một limiter dù diagram im lặng.
    public boolean isPortalDocumentListAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:document-list:ip:" + ipAddress,
                PORTAL_DOCUMENT_LIST_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // E3, DownloadZipRoute: "limitDb share-zip 12 per 600s" — con số lấy nguyên văn diagram.
    public boolean isPortalDocumentZipAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:portal:document-zip:ip:" + ipAddress,
                PORTAL_DOCUMENT_ZIP_LIMIT, Duration.ofSeconds(PORTAL_DOCUMENT_ZIP_WINDOW_SECONDS));
    }

    // RV H7: mỗi lượt ký tới 1000 URL — khuôn isPortalDocumentZipAllowed, nhưng theo user + workspace (đường nhân viên có danh tính).
    public boolean isReviewManifestAllowed(String userId, String workspaceId) {
        return checkRateLimit("ratelimit:review:manifest:" + userId + ":" + workspaceId,
                REVIEW_MANIFEST_LIMIT, Duration.ofSeconds(REVIEW_MANIFEST_WINDOW_SECONDS));
    }

    // F10 A4 (2026-08-28, AskUserQuestion): sequence không vẽ limiter nào cho accept/reject, nhưng
    // đây là hành động ADMIN+ có tác dụng phụ thật (accept tạo Task) — cùng tiền lệ isTaskCreateAllowed/
    // isMarketplaceToggleAllowed. Key theo userId (người bấm nút), không theo workspaceId: đây là hành
    // vi của một admin cụ thể, khác isMarketplaceToggleAllowed vốn cố ý áp trần cho cả team.
    public boolean isClientRequestActionAllowed(String userId) {
        return checkRateLimit("ratelimit:portal:client-request-action:" + userId,
                CLIENT_REQUEST_ACTION_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F11 (2026-08-28): sequence không vẽ limiter nào cho create/edit/delete/react/assign/resolve/reopen —
    // cùng khoảng trống diagram mà isTaskCreateAllowed/isClientRequestActionAllowed đã lấp trước đó, không
    // phải "diagram im lặng thì bỏ qua". Key theo userId (người bấm nút), một bucket dùng chung cho mọi
    // hành động comment thay vì tách theo từng loại: đây là các thao tác rẻ như nhau (một INSERT/UPDATE
    // trên TaskComment), không có lý do sản phẩm nào để cho phép chênh lệch giữa "gõ 200 comment/giờ" và
    // "resolve 200 action item/giờ".
    public boolean isTaskCommentActionAllowed(String userId) {
        return checkRateLimit("ratelimit:portal:task-comment-action:" + userId,
                TASK_COMMENT_ACTION_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F12 msg#69-71 — endpoint huỷ nhận email: công khai, không session, xác thực bằng JWT trong query string.
    // Key theo IP (không có userId trước khi token được verify), cùng hình dạng và cùng con số với
    // isGuestUnsubscribeAllowed/isPortalNotifyUnsubscribeAllowed — ba đường huỷ đăng ký của ba loại người
    // nhận khác nhau, không có lý do để cái này khắt khe hay dễ dãi hơn hai cái kia.
    //
    // Đây là chống DÒ CHỮ KÝ hàng loạt, không phải chống lạm dụng: thứ một token hợp lệ mở ra chỉ là tắt
    // email của chính chủ nhân nó. Ngưỡng vì thế rộng tay — chặn nhầm một người đang cố thoát khỏi hộp thư
    // là đúng cái sai mà F08 đã ghi lại (khoá đường huỷ nhận thư của người ngoài tổ chức thì thứ còn lại cho
    // họ là nút báo spam).
    public boolean isNotificationUnsubscribeAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:notification:unsubscribe:ip:" + ipAddress,
                NOTIFICATION_UNSUBSCRIBE_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F13: sequence không vẽ limiter cho bất kỳ endpoint nào của module này — cùng khoảng trống mà
    // isTaskCreateAllowed (F04)/isClientRequestActionAllowed (F10) đã lấp trước đó: hành động ADMIN có
    // tác dụng phụ thật (tính lương, xác nhận/hoàn tác chi trả, đổi % thưởng) vẫn cần trần dù diagram
    // im lặng. Key theo userId (người bấm nút) như isClientRequestActionAllowed, không theo workspaceId
    // — đây là hành vi của một admin cụ thể, khác isMarketplaceToggleAllowed vốn áp trần cho cả team.
    // GET endpoints (getPayrollData, getLockStatus, getBonusConfig) KHÔNG có limiter riêng, cùng tiền lệ
    // getMarketplaceTasks — đọc trong phiên đã xác thực, không phải bề mặt ẩn danh.
    public boolean isPayrollBonusCalculateAllowed(String userId) {
        return checkRateLimit("ratelimit:payroll:bonus-calculate:" + userId,
                PAYROLL_BONUS_CALCULATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isPayrollBonusRevertAllowed(String userId) {
        return checkRateLimit("ratelimit:payroll:bonus-revert:" + userId,
                PAYROLL_BONUS_REVERT_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isPayrollPaymentActionAllowed(String userId) {
        return checkRateLimit("ratelimit:payroll:payment-action:" + userId,
                PAYROLL_PAYMENT_ACTION_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isPayrollBonusConfigUpdateAllowed(String userId) {
        return checkRateLimit("ratelimit:payroll:bonus-config-update:" + userId,
                PAYROLL_BONUS_CONFIG_UPDATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    /**
     * Payroll period round A: create, rename, delete and Close of payroll periods — one bucket per admin (Lock/Unlock keep
     * the bonus-calculate/revert buckets). 60/hour: rare admin actions, same order as the other admin write buckets.
     */
    public boolean isPayrollPeriodWriteAllowed(String userId) {
        return checkRateLimit("ratelimit:payroll:period-write:" + userId, 60, Duration.ofHours(1));
    }

    // F14 Giai đoạn C: sequence không vẽ limiter cho endpoint nào của module này — cùng khoảng trống
    // isPayrollPaymentActionAllowed (F13)/isClientRequestActionAllowed (F10) đã lấp: hành động ADMIN có
    // tác dụng phụ thật (tạo/huỷ hoá đơn, ghi/xoá payment, di chuyển tiền cọc) vẫn cần trần dù diagram im
    // lặng. Key theo userId, không theo workspaceId — hành vi của một admin cụ thể. Một bucket riêng cho
    // mỗi endpoint ghi (§0 checklist), KHÔNG gộp chung: create/void/record/delete/billing-profile-write có
    // chi phí và tần suất dùng khác nhau đủ để không chia sẻ một trần.
    public boolean isFinanceInvoiceCreateAllowed(String userId) {
        return checkRateLimit("ratelimit:finance:invoice-create:" + userId,
                FINANCE_INVOICE_CREATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isFinanceInvoiceVoidAllowed(String userId) {
        return checkRateLimit("ratelimit:finance:invoice-void:" + userId,
                FINANCE_INVOICE_VOID_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isFinancePaymentRecordAllowed(String userId) {
        return checkRateLimit("ratelimit:finance:payment-record:" + userId,
                FINANCE_PAYMENT_RECORD_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isFinancePaymentDeleteAllowed(String userId) {
        return checkRateLimit("ratelimit:finance:payment-delete:" + userId,
                FINANCE_PAYMENT_DELETE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // Một bucket dùng chung cho create/update/delete BillingProfile — cùng chi phí (một UPDATE/INSERT/
    // DELETE đơn giản), cùng khuôn TASK_COMMENT_ACTION_LIMIT_PER_HOUR (F11) gộp create/edit/delete/react
    // vào một trần thay vì tách ba.
    public boolean isFinanceBillingProfileWriteAllowed(String userId) {
        return checkRateLimit("ratelimit:finance:billing-profile-write:" + userId,
                FINANCE_BILLING_PROFILE_WRITE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // generateInvoicePDF là chi phí NẶNG mỗi lần gọi (render PDF) — cùng con số/cửa sổ với
    // isPortalInvoicePdfAllowed (10/300s), nhưng key theo userId thay vì IP: đây là hành động admin đã
    // xác thực (verifyFinanceAccess), không phải bề mặt ẩn danh như đường portal.
    public boolean isFinancePdfGenerateAllowed(String userId) {
        return checkRateLimit("ratelimit:finance:pdf-generate:" + userId,
                FINANCE_PDF_GENERATE_LIMIT, Duration.ofSeconds(FINANCE_PDF_GENERATE_WINDOW_SECONDS));
    }

    // BG5 (2026-09-15, D-BG-9) — xuất XLSX backup task theo tháng: đọc cả bảng Task của workspace + dựng file trong RAM,
    // nặng cỡ render PDF nên cùng con số/cửa sổ với isFinancePdfGenerateAllowed, key theo userId (admin đã xác thực).
    public boolean isTaskExportAllowed(String userId) {
        return checkRateLimit("ratelimit:payroll:task-export:" + userId,
                FINANCE_PDF_GENERATE_LIMIT, Duration.ofSeconds(FINANCE_PDF_GENERATE_WINDOW_SECONDS));
    }

    // F15 Giai đoạn B — xem hằng số ở trên vì sao chỉ có ba stub này (không phải 11+4 method của cả
    // CrmActions/ShareLinkActions).
    public boolean isCrmClientCreateAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-create:" + userId,
                CRM_CLIENT_CREATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isCrmShareLinkCreateAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:share-link-create:" + userId,
                CRM_SHARE_LINK_CREATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isCrmShareLinkRevokeAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:share-link-revoke:" + userId,
                CRM_SHARE_LINK_REVOKE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F15 Giai đoạn G — D3 backlog: deleteClient/restoreClient/permanentlyDeleteClient. getTrashedClients/
    // getClientDetail đều là read, không cần limiter (cùng tiền lệ getClients/listClientShareLinks).
    public boolean isCrmClientDeleteAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-delete:" + userId,
                CRM_CLIENT_DELETE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isCrmClientRestoreAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-restore:" + userId,
                CRM_CLIENT_RESTORE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isCrmClientPermanentDeleteAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-permanent-delete:" + userId,
                CRM_CLIENT_PERMANENT_DELETE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isCrmClientMoveAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-move:" + userId,
                CRM_CLIENT_MOVE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isCrmClientReorderAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-reorder:" + userId,
                CRM_CLIENT_REORDER_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isCrmClientRenameAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-rename:" + userId,
                CRM_CLIENT_RENAME_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // Video review R3 (V01) — Brief autosave (one PUT per pause in typing, plus blur / close flushes).
    public boolean isProjectBriefSaveAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:project-brief-save:" + userId,
                PROJECT_BRIEF_SAVE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // W5-C — create / update / archive a client contact.
    public boolean isClientContactWriteAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-contact-write:" + userId,
                CLIENT_CONTACT_WRITE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // W5-C — invite (which messages the contact) / revoke.
    public boolean isClientInviteWriteAllowed(String userId) {
        return checkRateLimit("ratelimit:crm:client-invite-write:" + userId,
                CLIENT_INVITE_WRITE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // msg#47 — KEY THEO tokenHash (không theo IP): đây là lớp giới hạn THỨ HAI, chặn một token cụ thể bị
    // gọi quá tải bất kể từ bao nhiêu IP khác nhau, khác hẳn mục đích chống-brute-force của isPortalGateAllowed.
    public boolean isPortalShareTokenAllowed(String tokenHash) {
        return checkRateLimit("ratelimit:portal:share-token:" + tokenHash,
                PORTAL_SHARE_TOKEN_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    /**
     * P4 {@code B6}/{@code D6} (Giai đoạn B) — SUY RA, diagram không vẽ trần nào.
     *
     * <p>Đây là endpoint <b>người dùng thật gọi 30 giây một lần</b> và mỗi lượt là một upsert. Không
     * có trần thì một client hỏng (một vòng lặp mất kiểm soát, một tab treo retry) đủ sức làm ngập DB
     * trên VPS 2 GB, và guard duy nhất trước nó chỉ là "đã đăng nhập".
     *
     * <p><b>30/phút/user</b>, không phải 2: nhịp thật là 2/phút <i>mỗi tab</i>, và người dùng mở
     * nhiều tab là chuyện bình thường. 30 cho ~15 tab chạy song song mà vẫn chặn đứng một vòng lặp
     * (thứ tạo ra hàng trăm lượt/phút). Key theo {@code userId} — trần thuộc về người, không phải IP:
     * cả một văn phòng ngồi sau một IP là bình thường.
     *
     * <p>⚠️ <b>{@code checkRateLimit} fail CLOSED.</b> Redis chết ⇒ heartbeat trả 429 ⇒ bảng "đang
     * online" trống dần rồi rỗng. Với các control chống brute-force thì fail-closed là đúng; ở đây
     * hậu quả là <b>mất một tính năng hiển thị</b> chứ không phải mở một lỗ. Giữ nguyên hành vi chung
     * của lớp này thay vì thêm một nhánh fail-open riêng — nhưng ghi ra ({@code P4-16}) để lần sau
     * ai thấy "bảng online trống" thì biết nhìn Redis trước, đừng nhìn presence.
     */
    public boolean isPresenceHeartbeatAllowed(String userId) {
        return checkRateLimit("ratelimit:presence:heartbeat:" + userId,
                PRESENCE_HEARTBEAT_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    /**
     * P4 Giai đoạn {@code C6} (chốt 2026-09-05, {@code P4-10}) — cooldown 30 giây của nút "Làm mới"
     * bảng vàng, KEY THEO {@code workspaceId}, không theo {@code userId}.
     *
     * <p>Key theo workspace, không theo người gọi, là có chủ đích: tài nguyên đang được bảo vệ là
     * <b>chi phí tính lại</b> của một workspace (hai truy vấn tổng hợp trên {@code Task}; round A2 bỏ lượt đọc
     * {@code ErrorLog}), không phải hành vi của một cá nhân. Key theo {@code userId} sẽ cho phép hai
     * admin khác nhau của CÙNG workspace mỗi người bấm một lần trong 30 giây và vẫn buộc tính lại hai
     * lần — đúng chi phí mà cooldown này tồn tại để chặn. Cùng trục khoá với cache đọc ở {@code C4}
     * ({@code leaderboard:{workspaceId}}).
     *
     * <p>Trả về {@code false} khi đang trong cửa sổ cooldown — caller ném
     * {@link xyz.hustlytasker.common.exception.ErrorCode#LEADERBOARD_REFRESH_COOLDOWN}, KHÔNG PHẢI
     * {@code TOO_MANY_REQUESTS}, để client phân biệt được "đang chờ 30 giây" (toast bình thường, đúng
     * hành vi hệ cũ) với "bị chặn vì lạm dụng".
     */
    /**
     * P4 Giai đoạn {@code F4} — trần của {@code POST /api/v1/analytics/events}, <b>đếm theo số sự
     * kiện</b> chứ không theo số request.
     *
     * <p>Đây là khác biệt hình dạng duy nhất so với mọi method khác trong lớp này, và nó bắt buộc:
     * endpoint nhận một <b>lô</b> tối đa 50 sự kiện ({@code Q-P4-3} = (a)), nên một trần
     * "60 request/phút" thật ra cho phép <b>3000 hàng/phút/người</b>. Đếm theo request ở đây là đo
     * sai thứ — thứ cần bảo vệ là số dòng ghi vào {@code "Event"}, không phải số lần gõ cửa. Dùng
     * biến thể {@code delta} của {@code checkRateLimit}: một lô 50 tiêu 50 lượt.
     *
     * <p><b>600/phút/người</b> = 10 sự kiện/giây liên tục. Rộng gấp nhiều lần nhịp đo thật (hệ cũ
     * gom 5 sự kiện hoặc 1 giây một lần), nhưng chặn đứng một vòng lặp mất kiểm soát — thứ tạo ra
     * hàng chục nghìn dòng/phút. Key theo {@code userId}: endpoint đòi đăng nhập, nên định danh chắc
     * chắn hơn IP (một văn phòng NAT chung IP không làm phiền nhau).
     *
     * <p>⚠️ <b>Fail CLOSED</b> như cả lớp này ({@code P4-16}). Redis chết ⇒ mất dữ liệu đo lường,
     * không mở lỗ nào. Với một phễu analytics thì đó là đánh đổi đúng — và là lý do {@code D5} chấp
     * nhận mất sự kiện nhưng cấm mất <b>im lặng</b>: caller ném 429 thật, client giữ lô và gửi lại được.
     *
     * @param eventCount số sự kiện trong lô; caller đã kẹp {@code 1..50} bằng {@code @Size} trên DTO
     */
    public boolean isEventTrackingAllowed(String userId, int eventCount) {
        return checkRateLimit("ratelimit:analytics:events:" + userId,
                eventCount, EVENT_TRACKING_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isLeaderboardRefreshAllowed(String workspaceId) {
        return checkRateLimit("ratelimit:leaderboard:refresh:" + workspaceId,
                1, Duration.ofSeconds(LEADERBOARD_REFRESH_COOLDOWN_SECONDS));
    }

    /**
     * P2 Giai đoạn C — {@code POST .../integrations/scan}, <b>10 lượt / 60 giây / user</b>.
     *
     * <p>Khoá theo {@code userId} chứ không theo workspace: token tích hợp là của <b>cá nhân</b>
     * (bảng {@code IntegrationToken} unique theo {@code (userId, workspaceId, provider)}), nên hạn
     * mức phía provider mà lượt quét tiêu đến cũng là hạn mức của cá nhân đó. Khác {@code C6} của
     * P4, nơi thứ được bảo vệ là chi phí tính lại của cả workspace nên khoá theo workspace.
     *
     * <p>⚠️ Trước lượt vá 2026-09-08, {@code ScanFolderServiceImpl.checkRateLimit} là một method
     * <b>thân rỗng</b> kèm chú thích {@code // Implement limit logic}, trong khi ô tương ứng của
     * checklist đã đánh {@code [x]}.
     */
    public boolean isCloudScanAllowed(String userId) {
        return checkRateLimit("ratelimit:integration:scan:" + userId,
                CLOUD_SCAN_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    /**
     * P2 lượt 2 — {@code POST .../integrations/{provider}/connect}, <b>5 lượt / 60 giây / user</b>.
     * Trần thấp hơn {@code isCloudScanAllowed} có chủ đích: mỗi lượt gọi dựng một URL xác thực và
     * ký một {@code state} mới — rẻ hơn một lượt quét thật, nhưng không có lý do hợp lệ nào để một
     * người dùng bấm "kết nối" nhiều lần một phút.
     */
    public boolean isIntegrationConnectAllowed(String userId) {
        return checkRateLimit("ratelimit:integration:connect:" + userId,
                INTEGRATION_CONNECT_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isAvailabilityWriteAllowed(String userId) {
        return checkRateLimit("ratelimit:availability:write:" + userId,
                AVAILABILITY_WRITE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isBillingCheckoutAllowed(String userId) {
        return checkRateLimit("ratelimit:billing:checkout:" + userId,
                BILLING_CHECKOUT_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isBillingRedeemAllowed(String userId) {
        return checkRateLimit("ratelimit:billing:redeem:" + userId,
                BILLING_REDEEM_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isBillingAdminWriteAllowed(String userId) {
        return checkRateLimit("ratelimit:billing:admin:" + userId,
                BILLING_ADMIN_WRITE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isImpersonateAllowed(String callerUserId) {
        return checkRateLimit("ratelimit:auth:impersonate:" + callerUserId,
                IMPERSONATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    /** AF E2 — ghi của quản trị user hệ thống; key theo NGƯỜI GỌI, kiểm trước guard (cùng lý lẽ isImpersonateAllowed). */
    public boolean isSystemAdminWriteAllowed(String callerUserId) {
        return checkRateLimit("ratelimit:admin:users:" + callerUserId,
                SYSTEM_ADMIN_WRITE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    private boolean checkRateLimit(String key, int limit, Duration window) {
        return checkRateLimit(key, 1, limit, window);
    }

    private boolean checkRateLimit(String key, int delta, int limit, Duration window) {
        try {
            Long count = redisTemplate.opsForValue().increment(key, delta);
            if (count != null && count == delta) {
                // If this is the first request, set the expiration window
                redisTemplate.expire(key, window);
            }
            return count != null && count <= limit;
        } catch (Exception e) {
            log.error("Redis error checking rate limit for key: {}", key, e);
            // Fail CLOSED: đây là control chống brute-force/credential-stuffing
            return false;
        }
    }
}
