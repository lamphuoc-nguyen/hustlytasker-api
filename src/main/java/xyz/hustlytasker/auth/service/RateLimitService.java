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
    private static final int WORKSPACE_CREATE_LIMIT_PER_HOUR = 20;
    private static final int INVITE_CALLER_LIMIT_PER_HOUR = 40;
    private static final int INVITE_TARGET_LIMIT_PER_DAY = 5;
    private static final int MARKETPLACE_TOGGLE_LIMIT_PER_HOUR = 20;
    private static final int TASK_CLAIM_LIMIT_PER_HOUR = 60;
    private static final int REVIEW_UPLOAD_INITIATE_LIMIT_PER_HOUR = 100;
    private static final int SHARE_UNLOCK_LIMIT_PER_MINUTE = 5;
    private static final int GUEST_IDENTITY_LIMIT_PER_MINUTE = 10;
    private static final int SHARE_GATE_LIMIT_PER_MINUTE = 60;
    private static final int GUEST_COMMENT_LIMIT_PER_MINUTE = 10;
    private static final int GUEST_COMMENT_LIMIT_PER_HOUR = 60;
    private static final int GUEST_DECISION_LIMIT_PER_MINUTE = 5;
    private static final int SHARE_CONTENT_LIMIT_PER_MINUTE = 60;
    private static final int GUEST_PLAYBACK_LIMIT_PER_MINUTE = 30;
    private static final int GUEST_PIN_REQUEST_LIMIT_PER_HOUR = 5;
    private static final int GUEST_PIN_VERIFY_LIMIT_PER_MINUTE = 10;
    private static final int GUEST_UNSUBSCRIBE_LIMIT_PER_MINUTE = 20;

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

    public boolean isWorkspaceCreateAllowed(String userId) {
        return checkRateLimit("ratelimit:workspace:create:" + userId, WORKSPACE_CREATE_LIMIT_PER_HOUR, Duration.ofHours(1));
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
    public boolean isShareUnlockAllowed(String slug) {
        return checkRateLimit("ratelimit:review:share-unlock:slug:" + slug, SHARE_UNLOCK_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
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
