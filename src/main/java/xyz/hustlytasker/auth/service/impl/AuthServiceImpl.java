package xyz.hustlytasker.auth.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.dto.request.*;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.dto.response.VerifyOtpResponse;
import xyz.hustlytasker.auth.entity.*;
import xyz.hustlytasker.auth.repository.*;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.service.AuthMetrics;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.auth.dto.request.ChangePasswordRequest;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.dto.response.UserResponse;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.service.UserService;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    private final UserService userService;
    private final SessionRepository sessionRepository;
    private final LoginAttemptRepository loginAttemptRepository;
    private final PasswordResetOTPRepository passwordResetOTPRepository;
    private final EmailVerificationTokenRepository emailVerificationTokenRepository;

    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final RateLimitService rateLimitService;
    private final EmailService emailService;
    private final AuthMetrics authMetrics;
    private final AuditPort authAuditPort;
    // P5 MỤC 5 (2026-09-08) — ban đầu chỉ dùng trong impersonate/revertImpersonation. OC D6 (OPEN_ITEMS N11) mở rộng cho mọi
    // QUYẾT ĐỊNH theo thời gian của file: khoá tài khoản lúc login/refresh, hạn phiên, hạn token xác minh/đổi mật khẩu. Chỗ chỉ
    // ĐÓNG DẤU thời điểm (lastLoginAt, revokedAt, usedAt, expiresAt lúc phát…) cố ý giữ LocalDateTime.now() — đúng tiền lệ
    // P6-9/P7-10 (vá đúng chỗ bị chỉ tên, không lan sang chỗ khác).
    private final java.time.Clock clock;

    // QA VQ-09 (owner decision 2026-10-09) — a sign-in ends at most this many days after the real login, however often it is
    // refreshed: app.jwt.absolute-session-days (env JWT_ABSOLUTE_SESSION_DAYS). The 7-day refresh window slides inside it.
    // Setter-injected so the constructor (and the unit tests' @InjectMocks) keep their shape.
    private long absoluteSessionDays = 30;

    // VQ-09 — an impersonation session's own lifetime (7 days since P5). It is also its hard end: rotation never extends it.
    private static final Duration IMPERSONATION_LIFETIME = Duration.ofDays(7);

    @org.springframework.beans.factory.annotation.Value("${app.jwt.absolute-session-days:30}")
    public void setAbsoluteSessionDays(long absoluteSessionDays) {
        if (absoluteSessionDays < 1) {
            throw new IllegalStateException("app.jwt.absolute-session-days (JWT_ABSOLUTE_SESSION_DAYS) phải >= 1, hiện là "
                    + absoluteSessionDays);
        }
        this.absoluteSessionDays = absoluteSessionDays;
    }

    // F01-11: bỏ danh sách trắng ký tự ở lớp cuối ([A-Za-z\d@$!%*?&]{8,}) — nó khoá charset
    // của CẢ password, không chỉ yêu cầu "có ít nhất 1 ký tự đặc biệt". Hệ quả: một passphrase
    // dài, mạnh, có dấu cách/gạch ngang/gạch dưới ("correct horse battery-staple_9K") bị từ
    // chối, trong khi "Xx1@xxxx" (8 ký tự, yếu) được nhận — đi ngược mục đích của chính policy.
    // Giữ nguyên 4 lookahead về độ phức tạp (chữ thường/hoa/số/ký tự đặc biệt), chỉ đổi phần
    // đuôi từ whitelist charset sang ".{8,}" (chấp nhận mọi ký tự, không giới hạn thêm).
    private static final Pattern PASSWORD_PATTERN =
            Pattern.compile("^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[@$!%*?&]).{8,}$");

    // F01-11: BCrypt cắt im lặng ở 72 byte — mật khẩu 100 ký tự và 72 byte đầu của nó là CÙNG
    // một mật khẩu đối với passwordEncoder.matches(), user không được báo gì. Chặn tường minh
    // ở đây thay vì để hành vi cắt ngầm của thư viện quyết định.
    private static final int BCRYPT_MAX_PASSWORD_BYTES = 72;

    private static final Set<String> PASSWORD_BLACKLIST = Set.of(
            "Password123!", "Admin@123", "12345678@Aa", "QWERTY@123", "P@ssw0rd123!"
    );

    // Hash bcrypt giả cố định (cost=12) — dùng để burn CPU khi user không tồn tại
    // hoặc không có password local, tránh timing attack lộ email tồn tại hay không.
    private static final String DUMMY_PASSWORD_HASH =
            "$2b$12$TtazEHrtoxHWmvzZtdUgxuyxY2sojDMTjvfURdJTkvbIOdj99IiBq";

    // OC B7 (OPEN_ITEMS N15, Q-OC-7 = c, 2026-09-17): khoá đăng nhập theo cửa sổ trượt đọc từ LoginAttempt, thay bộ đếm
    // User.failedLoginAttempts không bao giờ hết hạn. Trước đó một IP bất kỳ gửi 5 mật khẩu sai mỗi 15 phút là giữ tài khoản
    // của người khác khoá mãi — và vì lockedUntil nằm trong User.isLockedAt, đá luôn phiên đang sống của chủ tài khoản.
    // Nay 5 lần sai từ cùng (tài khoản, IP) chỉ chặn IP đó cho tài khoản đó (không đụng lockedUntil); lockedUntil chỉ bật
    // khi cả tài khoản chạm 20 lần sai từ mọi IP. Cùng khuôn trần (link, IP) + trần chung của B5.
    private static final java.time.Duration LOGIN_FAILURE_WINDOW = java.time.Duration.ofMinutes(15);
    private static final int LOGIN_FAILURES_PER_IP_MAX = 5;
    private static final int LOGIN_FAILURES_PER_ACCOUNT_MAX = 20;
    private static final int ACCOUNT_LOCK_MINUTES = 15;
    // Chỉ dòng mang đúng lý do này được đếm — lượt bị chặn/khoá không được tự gia hạn khoá.
    private static final String FAIL_REASON_INVALID_CREDENTIALS = "Invalid credentials";

    @Override
    // noRollbackFor = AppException: các nhánh lỗi (sai password, account bị khóa) vẫn
    // cần PERSIST được failedLoginAttempts/lockedUntil/LoginAttempt trước khi throw để
    // báo lỗi cho controller — mặc định Spring rollback toàn bộ transaction khi gặp
    // RuntimeException, xóa mất chính những ghi nhận chống brute-force này. Đây là bug
    // khiến B2/B3 (khóa tài khoản sau 5 lần sai) không thực sự hoạt động dù logic đọc đúng.
    @Transactional(noRollbackFor = AppException.class)
    public AuthResponse login(LoginRequest request, ClientType clientType, String ipAddress, String userAgent) {
        if (!rateLimitService.isLoginIpAllowed(ipAddress)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        String emailOrUsername = request.getEmailOrUsername().toLowerCase().trim();
        User user = userService.findByEmail(emailOrUsername)
                .or(() -> userService.findByUsername(emailOrUsername))
                .orElse(null);

        // B2. Lockout check — không throw sớm ở đây nữa (xem giải thích bên dưới),
        // chỉ đánh dấu trạng thái để vẫn chạy bcrypt phía sau cho đồng đều thời gian
        // phản hồi, và để response trả về client giống hệt case sai password.
        // AF E0 (AF-13): role LOCKED — khoá thủ công, vĩnh viễn — đi cùng nhánh: bcrypt vẫn chạy, cùng
        // INVALID_CREDENTIALS, không đếm là lượt sai (khoá tay không phải đoán mật khẩu). Hệ cũ chặn ở
        // auth-actions.ts:307; thiếu dòng này thì mọi tài khoản script hệ cũ đã khoá đăng nhập lại được.
        LocalDateTime now = LocalDateTime.now(clock);
        boolean isLocked = user != null && user.isLockedAt(now);

        // OC B7: trần (tài khoản, IP). Kiểm TRƯỚC bcrypt như khoá — mật khẩu đúng từ IP đã chạm trần vẫn bị từ chối, nếu
        // không trần này chỉ chặn được việc báo "sai" chứ không chặn được việc đoán trúng.
        LocalDateTime windowStart = user != null ? loginFailureWindowStart(user, now) : null;
        boolean ipBlocked = !isLocked && user != null
                && loginAttemptRepository.countFailuresFromIpSince(user.getId(), ipAddress,
                        FAIL_REASON_INVALID_CREDENTIALS, windowStart) >= LOGIN_FAILURES_PER_IP_MAX;

        // Luôn chạy đúng 1 lần bcrypt.matches(), kể cả khi user không tồn tại, không có
        // password (OAuth-only), hoặc đang bị khóa — để thời gian phản hồi không tiết lộ
        // việc email có tồn tại hay không, hay tài khoản có đang bị lock hay không
        // (timing attack + error-code enumeration).
        String hashToCompare = (user != null && user.getPassword() != null)
                ? user.getPassword()
                : DUMMY_PASSWORD_HASH;
        boolean passwordMatches = passwordEncoder.matches(request.getPassword(), hashToCompare);
        boolean credentialsValid = (user != null && user.getPassword() != null && passwordMatches && !isLocked && !ipBlocked);

        if (ipBlocked) {
            // Cùng INVALID_CREDENTIALS như khoá — chặn theo IP không được thành oracle "tài khoản này có thật".
            AUDIT_LOG.warn("event=LOGIN_BLOCKED_ACCOUNT_IP userId={} ip={}", user.getId(), ipAddress);
            authMetrics.recordLoginFailed();
            loginAttemptRepository.save(LoginAttempt.builder()
                    .userId(user.getId())
                    .emailTried(emailOrUsername)
                    .ipAddress(ipAddress)
                    .userAgent(userAgent)
                    .success(false)
                    .failReason("Too many failed attempts from this IP")
                    .build());
            throw new AppException(ErrorCode.INVALID_CREDENTIALS);
        }

        if (isLocked) {
            // Client chỉ thấy INVALID_CREDENTIALS chung chung — KHÔNG dùng ACCOUNT_LOCKED
            // ở đây vì bản thân error code đó đã là oracle xác nhận tài khoản tồn tại và
            // đang bị khóa. Lý do khóa vẫn được ghi đầy đủ ở audit log nội bộ.
            AUDIT_LOG.warn("event=ACCOUNT_LOCKED userId={} ip={}", user.getId(), ipAddress);
            authMetrics.recordLoginFailed();
            loginAttemptRepository.save(LoginAttempt.builder()
                    .userId(user.getId())
                    .emailTried(emailOrUsername)
                    .ipAddress(ipAddress)
                    .userAgent(userAgent)
                    .success(false)
                    .failReason("Account locked")
                    .build());
            throw new AppException(ErrorCode.INVALID_CREDENTIALS);
        }

        if (!credentialsValid) {
            // Ghi dòng TRƯỚC khi đếm: câu đếm JPQL flush tự động nên lượt sai này nằm trong con số.
            loginAttemptRepository.save(LoginAttempt.builder()
                    .userId(user != null ? user.getId() : null)
                    .emailTried(emailOrUsername)
                    .ipAddress(ipAddress)
                    .userAgent(userAgent)
                    .success(false)
                    .failReason(FAIL_REASON_INVALID_CREDENTIALS)
                    .build());

            // OC B7: trần chung của tài khoản — chỉ ở đây mới bật lockedUntil (khoá mọi cửa, kể cả phiên đang sống).
            if (user != null && loginAttemptRepository.countFailuresSince(user.getId(),
                    FAIL_REASON_INVALID_CREDENTIALS, windowStart) >= LOGIN_FAILURES_PER_ACCOUNT_MAX) {
                user.setLockedUntil(now.plusMinutes(ACCOUNT_LOCK_MINUTES));
                userService.save(user);
                authMetrics.recordAccountLocked();
                AUDIT_LOG.warn("event=ACCOUNT_LOCKED userId={} ip={}", user.getId(), ipAddress);
            }

            authMetrics.recordLoginFailed();
            if (user != null) {
                AUDIT_LOG.warn("event=LOGIN_FAILED userId={} email={} ip={} reason=Invalid_credentials", user.getId(), emailOrUsername, ipAddress);
            } else {
                AUDIT_LOG.warn("event=LOGIN_FAILED email={} ip={} reason=Invalid_credentials", emailOrUsername, ipAddress);
            }

            throw new AppException(ErrorCode.INVALID_CREDENTIALS);
        }

        // Chỉ tiết lộ "email chưa verify" SAU KHI password đã được xác nhận đúng —
        // tránh dùng error code này làm oracle dò email mà không cần biết password.
        if (Boolean.FALSE.equals(user.getEmailVerified())) {
            throw new AppException(ErrorCode.EMAIL_NOT_VERIFIED);
        }

        // Login success
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setLastLoginAt(LocalDateTime.now());
        user.setLastLoginIp(ipAddress);
        userService.save(user);

        loginAttemptRepository.save(LoginAttempt.builder()
                .userId(user.getId())
                .emailTried(emailOrUsername)
                .ipAddress(ipAddress)
                .userAgent(userAgent)
                .success(true)
                .build());

        authMetrics.recordLoginSuccess();
        AUDIT_LOG.info("event=LOGIN_SUCCESS userId={} ip={} clientType={}", user.getId(), ipAddress, clientType);

        return createSessionAndGenerateTokens(user, clientType, ipAddress, userAgent);
    }

    /**
     * OC B7 — đầu cửa sổ đếm lượt sai: 15 phút trước, nhưng không sớm hơn lần đăng nhập thành công hay lần đổi/đặt lại mật
     * khẩu gần nhất. Giữ đúng hành vi của bộ đếm cũ ("đăng nhập đúng thì về 0", resetPassword gỡ khoá — F01-10) mà không cần
     * xoá dòng LoginAttempt nào: bảng vẫn là nhật ký pháp y 90 ngày.
     */
    private LocalDateTime loginFailureWindowStart(User user, LocalDateTime now) {
        LocalDateTime start = now.minus(LOGIN_FAILURE_WINDOW);
        if (user.getLastLoginAt() != null && user.getLastLoginAt().isAfter(start)) {
            start = user.getLastLoginAt();
        }
        if (user.getLastPasswordChangedAt() != null && user.getLastPasswordChangedAt().isAfter(start)) {
            start = user.getLastPasswordChangedAt();
        }
        return start;
    }

    @Override
    // noRollbackFor = AppException: nhánh "tài khoản bị khoá" bên dưới revoke session RỒI mới
    // throw — mặc định Spring rollback toàn bộ transaction khi gặp RuntimeException, xoá mất
    // đúng cái revoke đó và biến nó thành no-op. Cùng bug đã gặp ở login()/verifyOtp().
    @Transactional(noRollbackFor = AppException.class)
    public AuthResponse refresh(String rawRefreshToken, ClientType clientType, String ipAddress, String userAgent) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }

        String refreshTokenHash = jwtUtil.hashToken(rawRefreshToken);
        Optional<Session> activeSession = sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate(refreshTokenHash);
        if (activeSession.isEmpty()) {
            // F01-8: PESSIMISTIC_WRITE ở query trên đã đúng chỗ để tránh 2 request refresh đồng
            // thời cùng đọc thấy session "chưa revoke" — nhưng phần PHÁT HIỆN chưa từng được
            // viết. Không tìm thấy session ACTIVE khớp hash có 2 khả năng: token bịa, hoặc
            // token THẬT đã bị rotate trước đó (revoked) và đang bị dùng lại — chính là tín
            // hiệu token bị đánh cắp mà cơ chế rotation tồn tại để phát hiện. Phân biệt bằng
            // cách tra lại không lọc revokedAt.
            detectAndHandleRefreshTokenReuse(refreshTokenHash, ipAddress);
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }
        Session session = activeSession.get();

        LocalDateTime now = LocalDateTime.now(clock);
        if (!session.isValid(now)) {
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }

        // QA VQ-09 (ACC-13/ACC-19) — every rotation used to start a fresh 7-day window, so refreshing once a week kept a sign-in
        // alive forever (impersonation included). The sign-in's real login time and hard end now ride along every rotation
        // (V77); at the hard end the user signs in again. Not revoked here, same as the plain-expiry branch above: revoking would
        // turn the client's next retry of this token into a "reuse" and log the user out of every device.
        SignIn signIn = signInOf(session);
        if (!now.isBefore(signIn.absoluteExpiresAt())) {
            AUDIT_LOG.info("event=REFRESH_DENIED_ABSOLUTE_CAP userId={} sessionId={} ip={}",
                    session.getUserId(), session.getId(), ipAddress);
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }

        User user = userService.findById(session.getUserId())
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // lockedUntil trước đây chỉ được kiểm ở login(), nên khoá tài khoản hoàn toàn vòng
        // qua được bằng refresh token: cứ 15 phút đổi access token mới, đồng thời rotate ra
        // refresh token mới 7 ngày, lặp vô hạn — phiên đang chạy chưa bao giờ bị khoá chạm
        // tới. Revoke luôn session thay vì chỉ từ chối, để không phải chặn lại mỗi lần.
        // Vẫn trả INVALID_TOKEN generic (không dùng ACCOUNT_LOCKED) — cùng lý do chống
        // oracle đã ghi ở login() và ở ErrorCode 1004.
        // AF E0 (AF-13): cùng vị ngữ User.isLockedAt — role LOCKED trước đây refresh được vô hạn như chưa từng bị khoá.
        if (user.isLockedAt(LocalDateTime.now(clock))) {
            session.setRevokedAt(LocalDateTime.now());
            sessionRepository.save(session);
            AUDIT_LOG.warn("event=REFRESH_DENIED_ACCOUNT_LOCKED userId={} ip={}", user.getId(), ipAddress);
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }

        // An impersonation session only lives as long as its impersonator is still a system admin —
        // a demoted or deleted admin must not keep acting as someone else by refreshing.
        String impersonatorId = session.getImpersonatorId();
        if (impersonatorId != null) {
            boolean impersonatorStillAdmin = userService.findById(impersonatorId)
                    .map(impersonator -> impersonator.getRole() == UserRole.ADMIN)
                    .orElse(false);
            if (!impersonatorStillAdmin) {
                session.setRevokedAt(LocalDateTime.now());
                sessionRepository.save(session);
                AUDIT_LOG.warn("event=REFRESH_DENIED_IMPERSONATOR_NOT_ADMIN userId={} impersonatorId={} ip={}",
                        user.getId(), impersonatorId, ipAddress);
                throw new AppException(ErrorCode.INVALID_TOKEN);
            }
        }

        // Rotate refresh token: revoke current session
        session.setRevokedAt(LocalDateTime.now());
        sessionRepository.save(session);

        // Issue new session and tokens. The impersonator carries over: before, the first refresh (every
        // 15 minutes) silently turned an impersonation into a plain session as the target — no claim
        // in the token, revert refused, and the password-change block gone. So does the sign-in (VQ-08/VQ-09).
        return createSessionAndGenerateTokens(user, clientType, ipAddress, userAgent, impersonatorId, signIn);
    }

    @Override
    @Transactional
    public void logout(String rawRefreshToken, String userId, String accessSessionId) {
        // Refresh token (hoặc, từ QA VQ-08, claim `sid` của access token) là thứ DUY NHẤT định danh được session của đúng
        // thiết bị đang gọi. Trước đây còn một nhánh fallback theo userId dùng findByUserIdAndRevokedAtIsNull()
        // .findFirst() — query không có ORDER BY nên nó revoke một session BẤT KỲ: logout ở
        // máy A đá session của máy B, còn session của A vẫn sống. Ai muốn dọn sạch mọi thiết
        // bị thì đã có logoutAllDevices(); logout không định danh được thiết bị thì không có gì để
        // revoke, và im lặng revoke bừa tệ hơn hẳn không revoke.
        //
        // QA VQ-08 (ACC-07): ends the whole SIGN-IN (Session.familyId, V77) — whichever of its rotated rows the cookie names —
        // and the JWT filter then refuses every access token carrying that `sid`, copies included.
        LocalDateTime now = LocalDateTime.now();
        boolean revokedAny = false;
        String endedFamily = null;

        if (rawRefreshToken != null && !rawRefreshToken.isBlank()) {
            Optional<Session> session = sessionRepository.findByRefreshTokenHashAndRevokedAtIsNull(jwtUtil.hashToken(rawRefreshToken));
            if (session.isPresent()) {
                endedFamily = endSignIn(session.get(), now);
                revokedAny = true;
                AUDIT_LOG.info("event=SESSION_REVOKE userId={} sessionId={}", session.get().getUserId(), session.get().getId());
            }
        }

        // The access token names this device's sign-in too: without a (live) refresh cookie — expired, or a client that kept
        // only the access token — logout still ends it. Only ever one of the caller's own sign-ins.
        // r3-final: run twice, for the reason given in endSignIn (a refresh of this sign-in committing meanwhile).
        if (accessSessionId != null && userId != null && !accessSessionId.equals(endedFamily)) {
            int ended = sessionRepository.revokeFamilyOfUser(accessSessionId, userId, now);
            ended += sessionRepository.revokeFamilyOfUser(accessSessionId, userId, now);
            if (ended > 0) {
                revokedAny = true;
                AUDIT_LOG.info("event=SESSION_REVOKE userId={} familyId={} via=access_token", userId, accessSessionId);
            }
        }

        if (!revokedAny) {
            AUDIT_LOG.info("event=SESSION_REVOKE_NOOP reason=no_live_session userId={}", userId);
        }
    }

    /**
     * QA VQ-08 — ends the sign-in {@code session} belongs to (every live row of its family; access tokens naming it are refused
     * from now on) and returns the family id. A row written before V77 has no family: only that row is revoked ({@code null}).
     */
    private String endSignIn(Session session, LocalDateTime now) {
        if (session.getFamilyId() != null) {
            sessionRepository.revokeFamily(session.getFamilyId(), now);
            // r3-final — the SAME statement a second time, on purpose. A refresh of this sign-in may be running: it holds the
            // presented row (FOR UPDATE), revokes it and inserts the rotated row of the same family. The first UPDATE then
            // waits for that lock, and under READ COMMITTED it re-checks only the rows of its own snapshot: it skips the
            // presented row (revoked by now) and never sees the rotated one — the sign-in kept a live row, and the access token
            // that refresh issued kept working after logout. The first statement returns only after that refresh committed,
            // and the second one takes a new snapshot that includes the rotated row. (Two refreshes of one sign-in inside a
            // single logout would need a client racing itself; the web app runs logout and refresh under one cross-tab lock.)
            sessionRepository.revokeFamily(session.getFamilyId(), now);
            return session.getFamilyId();
        }
        session.setRevokedAt(now);
        sessionRepository.save(session);
        return null;
    }

    /**
     * r3-final — "every device": every session of {@code userId}, and every impersonation {@code userId} started as an admin
     * (those rows carry the victim's userId, so the first statement never reaches them). Both statements run twice, for the
     * reason given in {@link #endSignIn}: a refresh committing meanwhile leaves its rotated row outside the first snapshot, and
     * that row — unlike the access token it issued, which carries the old {@code sessionVersion} — could still be refreshed
     * into a working session after sign-out-everywhere or a password change/reset.
     */
    private void endEverySignInOf(String userId, LocalDateTime now) {
        for (int pass = 0; pass < 2; pass++) {
            sessionRepository.revokeAllByUserId(userId, now);
            sessionRepository.revokeImpersonationsStartedBy(userId, now);
        }
    }

    @Override
    @Transactional
    public void logoutAllDevices(String userId, String impersonatorId) {
        // r3-final (H22, same as changePassword below): during an impersonation `userId` is the VICTIM — "sign out everywhere"
        // would end every real device of theirs (all sessions revoked, sessionVersion bumped) for an action they never took.
        // Refused before any write. `impersonatorId` is the JWT claim, passed by the controller.
        if (impersonatorId != null) {
            AUDIT_LOG.warn("event=IMPERSONATE_ACTION_BLOCKED action=logoutAllDevices impersonatorId={} targetUserId={}",
                    impersonatorId, userId);
            throw new AppException(ErrorCode.IMPERSONATE_ACTION_BLOCKED);
        }

        User user = userService.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // Increment sessionVersion to instantly invalidate all JWT tokens
        user.setSessionVersion(user.getSessionVersion() + 1);
        userService.save(user);

        // Revoke all sessions in DB — and the impersonations this user (an admin) started, which carry the victim's userId.
        endEverySignInOf(userId, LocalDateTime.now());

        AUDIT_LOG.info("event=LOGOUT_ALL_DEVICES userId={}", user.getId());
    }

    @Override
    @Transactional
    public void signup(SignupRequest request, String ipAddress, String baseUrl) {
        if (!rateLimitService.isSignupIpAllowed(ipAddress)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        String email = request.getEmail().toLowerCase().trim();
        String username = request.getUsername().toLowerCase().trim();

        if (!rateLimitService.isSignupEmailAllowed(email)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // QA VQ-35: findByEmail ignores case now (a row stored with capitals by older code still counts), and createUser below
        // turns the race this check cannot see — two signups for one address at once — into the same error, via the V78 index.
        if (userService.findByEmail(email).isPresent() || userService.findByUsername(username).isPresent()) {
            throw new AppException(ErrorCode.USER_ALREADY_EXISTS);
        }

        validatePasswordPolicy(request.getPassword());

        User user = User.builder()
                .username(username)
                .email(email)
                .password(passwordEncoder.encode(request.getPassword()))
                .displayName(request.getDisplayName() != null ? request.getDisplayName() : username)
                .role(UserRole.USER)
                .emailVerified(false)
                .authProvider("email")
                .sessionVersion(0)
                .failedLoginAttempts(0)
                .build();

        User savedUser = userService.createUser(user);

        // Generate email verification token
        String rawToken = UUID.randomUUID().toString();
        String tokenHash = jwtUtil.hashToken(rawToken);

        EmailVerificationToken verificationToken = EmailVerificationToken.builder()
                .userId(savedUser.getId())
                .email(email)
                .tokenHash(tokenHash)
                .purpose("EMAIL_VERIFICATION")
                .expiresAt(LocalDateTime.now().plusHours(24))
                .build();

        emailVerificationTokenRepository.save(verificationToken);

        // N109: the web page calls the API and shows the result; the API alone answers raw JSON.
        String verifyUrl = baseUrl + "/verify-email?token=" + rawToken;
        emailService.sendVerificationEmail(email, verifyUrl);
    }

    @Override
    @Transactional
    public void verifyEmail(String rawToken) {
        String tokenHash = jwtUtil.hashToken(rawToken);
        // F01-6: purpose="EMAIL_VERIFICATION" trong chính query — trước đây tra không lọc
        // purpose, nên một PASSWORD_RESET exchange token (sinh ở verifyOtp) cũng đổi được ở
        // đây để đánh dấu emailVerified=true. Cùng bảng, 2 loại token, phải phân biệt bằng
        // query chứ không phải đọc rồi so sánh.
        EmailVerificationToken token = emailVerificationTokenRepository
                .findByTokenHashAndPurposeAndUsedAtIsNull(tokenHash, "EMAIL_VERIFICATION")
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_TOKEN));

        if (token.isExpired(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.EXPIRED_TOKEN);
        }

        token.setUsedAt(LocalDateTime.now());
        emailVerificationTokenRepository.save(token);

        User user = userService.findById(token.getUserId())
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        user.setEmailVerified(true);
        user.setEmailVerifiedAt(LocalDateTime.now());
        userService.save(user);
    }

    @Override
    @Transactional
    public void forgotPassword(ForgotPasswordRequest request, String ipAddress) {
        String email = request.getEmail().toLowerCase().trim();

        // F01-9: tính cả 2 vế TRƯỚC rồi mới ||. Java short-circuit trên "isOtpRequestAllowed(email)
        // || isOtpRequestAllowed(ipAddress)" khiến vế IP không được gọi (nên counter Redis của
        // nó không tăng) mỗi khi vế email đã vượt hạn mức trước — 1 attacker dí 1 email tới hạn
        // rồi đổi sang email khác sẽ thấy hạn mức IP thấp hơn thực tế đáng lẽ phải có.
        boolean emailAllowed = rateLimitService.isOtpRequestAllowedByEmail(email);
        boolean ipAllowed = rateLimitService.isOtpRequestAllowedByIp(ipAddress);
        if (!emailAllowed || !ipAllowed) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        userService.findByEmail(email).ifPresent(user -> issuePasswordResetOtp(user, email, ipAddress));
        // Note: Generic response prevents email enumeration attacks
    }

    /**
     * AF E2 — lõi phát OTP tách khỏi {@link #forgotPassword} để {@code UserAdminServiceImpl.triggerPasswordReset} dùng lại, không
     * nhân đôi: vô hiệu mọi OTP còn sống của email, sinh + hash mã 6 số, hạn 10 phút, gửi thư. Không kiểm trần, không kiểm tồn tại —
     * caller lo (luồng công khai giữ trả lời chung chung chống dò email).
     */
    @Override
    @Transactional
    public void issuePasswordResetOtp(User user, String email, String ipAddress) {
        passwordResetOTPRepository.invalidateAllActiveForEmail(email, LocalDateTime.now());

        String rawOtp = generate6DigitOtp();
        String otpHash = jwtUtil.hashToken(rawOtp);

        PasswordResetOTP otp = PasswordResetOTP.builder()
                .userId(user.getId())
                .email(email)
                .otpHash(otpHash)
                .purpose("PASSWORD_RESET")
                .ipAddress(ipAddress)
                .attemptCount(0)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();

        passwordResetOTPRepository.save(otp);
        emailService.sendOtpEmail(email, rawOtp);
    }

    @Override
    // Cùng lý do như login(): nhánh OTP sai phải PERSIST attemptCount/invalidatedAt
    // trước khi throw INVALID_OTP, nếu không giới hạn 5 lần thử sẽ không bao giờ có hiệu lực.
    @Transactional(noRollbackFor = AppException.class)
    public VerifyOtpResponse verifyOtp(VerifyOtpRequest request) {
        String email = request.getEmail().toLowerCase().trim();
        String rawOtp = request.getOtp().trim();

        PasswordResetOTP otp = passwordResetOTPRepository.findLatestActiveOtpForUpdate(email, LocalDateTime.now())
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_OTP));

        String inputOtpHash = jwtUtil.hashToken(rawOtp);
        if (!otp.getOtpHash().equals(inputOtpHash)) {
            int attempts = otp.getAttemptCount() + 1;
            otp.setAttemptCount(attempts);
            if (attempts >= 5) {
                otp.setInvalidatedAt(LocalDateTime.now());
            }
            passwordResetOTPRepository.save(otp);
            throw new AppException(ErrorCode.INVALID_OTP);
        }

        // Correct OTP
        otp.setConsumedAt(LocalDateTime.now());
        passwordResetOTPRepository.save(otp);

        // Create exchange reset token (valid 5 minutes)
        String rawResetToken = UUID.randomUUID().toString();
        String resetTokenHash = jwtUtil.hashToken(rawResetToken);

        EmailVerificationToken resetExchangeToken = EmailVerificationToken.builder()
                .userId(otp.getUserId())
                .email(email)
                .tokenHash(resetTokenHash)
                .purpose("PASSWORD_RESET")
                .expiresAt(LocalDateTime.now().plusMinutes(5))
                .build();

        emailVerificationTokenRepository.save(resetExchangeToken);

        return VerifyOtpResponse.builder()
                .resetToken(rawResetToken)
                .message("Xác thực OTP thành công. Vui lòng sử dụng resetToken để đổi mật khẩu.")
                .build();
    }

    @Override
    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        String rawResetToken = request.getResetToken();
        validatePasswordPolicy(request.getNewPassword());

        String resetTokenHash = jwtUtil.hashToken(rawResetToken);
        // F01-6: purpose="PASSWORD_RESET" trong query, cùng cách vừa áp dụng cho verifyEmail —
        // trước đây tra không lọc purpose rồi mới so sánh purpose ở dưới; đúng hướng nhưng lệch
        // nguyên tắc "lọc trong query" nên sửa luôn cho nhất quán 2 chiều.
        EmailVerificationToken exchangeToken = emailVerificationTokenRepository
                .findByTokenHashAndPurposeAndUsedAtIsNull(resetTokenHash, "PASSWORD_RESET")
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_TOKEN));

        if (exchangeToken.isExpired(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.EXPIRED_TOKEN);
        }

        exchangeToken.setUsedAt(LocalDateTime.now());
        emailVerificationTokenRepository.save(exchangeToken);

        User user = userService.findById(exchangeToken.getUserId())
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // user.getPassword() có thể null với tài khoản chỉ đăng nhập qua Google — trường
        // hợp này không có "password cũ" để so sánh, coi như luôn được phép đặt password mới.
        if (user.getPassword() != null && passwordEncoder.matches(request.getNewPassword(), user.getPassword())) {
            throw new AppException(ErrorCode.PASSWORD_ALREADY_USED);
        }

        // Update password with BCrypt(strength 12)
        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        user.setLastPasswordChangedAt(LocalDateTime.now());

        // F01-10: chứng minh được quyền sở hữu email (đã qua OTP + exchange token) đủ mạnh để
        // gỡ khoá do đoán mật khẩu — trước đây thiếu 2 dòng này, user quên mật khẩu → khoá do
        // 5 lần sai → đặt lại mật khẩu mới thành công → vẫn không đăng nhập được thêm 15 phút,
        // với thông báo INVALID_CREDENTIALS chung chung (đúng thiết kế chống oracle) khiến họ
        // tưởng mật khẩu mới sai và thử tiếp tới khi bị khoá lại.
        user.setLockedUntil(null);
        user.setFailedLoginAttempts(0);

        // Increment sessionVersion and revoke all sessions
        user.setSessionVersion(user.getSessionVersion() + 1);
        userService.save(user);

        // r3-final: an admin's reset also ends the impersonations they started (rows carrying the victim's userId).
        endEverySignInOf(user.getId(), LocalDateTime.now());

        // Send alert notification
        emailService.sendPasswordChangedNotification(user.getEmail());

        AUDIT_LOG.info("event=PASSWORD_RESET userId={} ip=unknown", user.getId()); // Without HttpServletRequest, IP is unknown here unless passed from controller
    }

    /**
     * {@inheritDoc}
     *
     * <h2>Thu tu cac buoc KHONG tuy tien</h2>
     * Thu hoi session phai xay ra <b>TRUOC</b> khi tao session moi cho chinh nguoi goi. Dao lai thi
     * {@code revokeAllByUserId} se thu hoi luon cai vua tao, va nguoi vua doi mat khau bi da ra ngay
     * luot goi ke tiep — mot loi ma moi test "doi mat khau tra ve 200" deu xanh, chi lo o request
     * SAU do. Do la ly do {@code C10} bat buoc test tich hop di hai luot request that.
     *
     * <h2>Vi sao phai thu hoi session, khong chi bump {@code sessionVersion}</h2>
     * He cu chi bump {@code sessionVersion} ({@code profile-actions.ts:587-594}) vi no khong co bang
     * session — cookie JWT la tat ca. Repo nay thi CO: {@code Session} luu refresh token. Bump
     * {@code sessionVersion} giet moi <i>access</i> token dang song, nhung mot thiet bi khac con giu
     * <i>refresh</i> token hop le chi can goi {@code /refresh} la nhan access token moi mang
     * {@code sessionVersion} MOI — va di tiep nhu chua co gi xay ra. Nghia la neu thieu dong thu hoi,
     * loi hua "doi mat khau thi da cac thiet bi khac" sai mot cach im lang: dung o tang JWT va sai o
     * tang refresh. {@code resetPassword} ngay tren da thu hoi vi cung ly do (D8: mot khuon, khong
     * phai hai co che).
     *
     * <h2>C8 — KHONG co nhanh impersonation, va co y khong dung san cho cam</h2>
     * ⚠️ Sequence msg#17 ve mot nhanh chan doi mat khau khi dang o phien impersonation
     * ({@code profile-actions.ts:549-554}, "AUDIT R14"): principal cua phien la NAN NHAN bi dong vai,
     * nen ham nay se doi mat khau cua HO — chiem tai khoan im lang, va hieu luc con song lau hon TTL
     * cua phien impersonation. {@code P5 · Impersonation} hien <b>0 file</b> nen guard khong co gi de
     * hoi, va chu du an chot (a) 2026-09-04: build phan con lai, ghi no nhanh nay thanh
     * {@code OPEN_ITEMS} <b>H22</b>, kich hoat = <i>ngay P5 viet dong code dau tien</i>.
     *
     * <p>Co y <b>KHONG</b> dung san mot {@code isImpersonating()} tra {@code false} cung: mot guard
     * luon xanh la guard khong test duoc, va no con te hon viec khong co gi — nguoi doc sau se thay
     * lop bao ve "da co" roi khong kiem lai. Dung hinh dang {@code P7-15}.
     *
     * <h2>Khong gui email "mat khau da doi"</h2>
     * {@code resetPassword} co goi {@code sendPasswordChangedNotification}; ham nay KHONG, va do la
     * theo he cu ({@code profile-actions.ts:535-610} khong gui thu). Ly do hop ly: luong reset la
     * luong cong khai nen la thu do la canh bao cho chu tai khoan rang ai do vua dung email cua ho;
     * o day nguoi doi da dang nhap va dang nhin man hinh. Them thu = doi hanh vi nguoi dung (§1.1),
     * nen neu muon thi phai la quyet dinh tuong minh, khong phai "cho dong bo".
     */
    @Override
    @Transactional
    public AuthResponse changePassword(String callerUserId, String impersonatorId,
                                       ChangePasswordRequest request,
                                       ClientType clientType, String ipAddress, String userAgent) {
        // OPEN_ITEMS H22 (P8-7) / sequence P8 msg#17 — dong no ghi tu 2026-09-04, dieu kien kich
        // hoat la "ngay P5 viet dong code dau tien" (2026-09-06). Nhanh nay dung TRUOC ca rate
        // limit: mot thao tac bi cam thi khong duoc tieu quota cua nan nhan.
        //
        // Vi sao nhanh nay dang gia: changePassword bump sessionVersion (C5) va thu hoi MOI refresh
        // token, nen neu khong chan, mot admin dang dong vai se da nan nhan ra khoi moi thiet bi
        // bang mot hanh dong ho khong he thuc hien. Mat khau hien tai van la rao chan doc lap - no
        // KHONG thay the guard nay, vi mot admin biet mat khau cu (vi du vua reset ho) van di qua.
        //
        // `impersonatorId` den tu CLAIM TRONG JWT (controller doc CustomUserDetails), khong phai
        // than request. CO Y khong doc SecurityContextHolder trong service: mot guard chi hoat dong
        // khi co filter chay la guard khong unit-test duoc, dung hinh dang P7-15 da ghi.
        if (impersonatorId != null) {
            AUDIT_LOG.warn("event=IMPERSONATE_ACTION_BLOCKED action=changePassword "
                    + "impersonatorId={} targetUserId={} ip={}", impersonatorId, callerUserId, ipAddress);
            throw new AppException(ErrorCode.IMPERSONATE_ACTION_BLOCKED);
        }

        // C7 / D11 — tran dem theo nguoi goi, tang cho MOI luot ke ca luot sai mat khau hien tai.
        if (!rateLimitService.isPasswordChangeAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        User user = userService.findById(callerUserId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // C2 / D9 — tai khoan Google chua tung co mat khau: khong co "mat khau hien tai" de so.
        // Thong diep nguyen van he cu, xem ErrorCode.PASSWORD_NOT_SET_GOOGLE_ACCOUNT.
        if (user.getPassword() == null) {
            throw new AppException(ErrorCode.PASSWORD_NOT_SET_GOOGLE_ACCOUNT);
        }

        // C3 — kiem mat khau hien tai TRUOC khi cham chinh sach mat khau moi, cung thu tu he cu.
        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPassword())) {
            AUDIT_LOG.info("event=PASSWORD_CHANGE_FAILED userId={} ip={} reason=current_password_mismatch",
                    callerUserId, ipAddress);
            throw new AppException(ErrorCode.PASSWORD_CURRENT_INCORRECT);
        }

        // C4 — TAI DUNG validator cua F01-11, khong viet ban thu hai.
        validatePasswordPolicy(request.getNewPassword());

        // Cung guard resetPassword da co: mat khau moi khong duoc trung mat khau dang dung. O day
        // guard nay CHAC CHAN chay duoc (khac resetPassword, noi `password` co the null) vi nhanh
        // null da bi chan o tren.
        if (passwordEncoder.matches(request.getNewPassword(), user.getPassword())) {
            throw new AppException(ErrorCode.PASSWORD_ALREADY_USED);
        }

        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        // C6 — dau vet con lai trong du lieu sau thao tac. He cu KHONG dat cot nay (no chi ghi
        // password + sessionVersion); day la SUY RA, cung khuon resetPassword. No cung chinh la ve
        // (a) cua luat P7 F1 — thu cho phep dong audit ben duoi duoc BOC thay vi de tran.
        user.setLastPasswordChangedAt(LocalDateTime.now());
        // C5 — giet moi access token dang song cua tai khoan nay.
        user.setSessionVersion(user.getSessionVersion() + 1);
        userService.save(user);

        // C5 — va giet moi refresh token, neu khong thiet bi khac chi can /refresh la quay lai.
        // PHAI dung truoc createSessionAndGenerateTokens — xem javadoc tren.
        // r3-final: and the impersonations this admin started (rows carrying the victim's userId) — same promise.
        endEverySignInOf(user.getId(), LocalDateTime.now());

        recordPasswordChangedAudit(callerUserId);
        AUDIT_LOG.info("event=PASSWORD_CHANGED userId={} ip={}", callerUserId, ipAddress);

        // msg#24 — cap lai credential cho chinh nguoi vua doi, de ho khong bi da ra.
        return createSessionAndGenerateTokens(user, clientType, ipAddress, userAgent);
    }

    /**
     * C9 / D10 — dong {@code AuditLog} cho {@code auth.password_changed}.
     *
     * <p><b>BOC try/catch — luat P7 F1 ve (a).</b> Hang {@code User} con nguyen sau thao tac va
     * {@code lastPasswordChangedAt} vua duoc dat chinh la vet, nen mat mot dong audit khong lam mat
     * dau. Ve (b) thoa (caller {@code @Transactional}) — nhung luat doi CA HAI moi duoc de tran.
     *
     * <p>⚠️ Ca hai truc tenant {@code null} — xem javadoc {@link AuthAuditPort}. Va luu y dong
     * {@code AUDIT_LOG} SLF4J ngay canh call site KHONG phai ban sao thua: no la vet du phong khi
     * INSERT hong, cung cach {@code workspace.hard_deleted} cua cron da lam.
     */
    private void recordPasswordChangedAudit(String userId) {
        try {
            authAuditPort.record(null, null, userId, "auth.password_changed", "User", userId);
        } catch (RuntimeException e) {
            log.warn("auth.password_changed audit_write_failed userId={}", userId, e);
        }
    }

    @Override
    @Transactional
    public AuthResponse loginWithOAuth2(String userId, ClientType clientType, String ipAddress, String userAgent) {
        User user = userService.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // AF E0 (AF-13, D-AF-20): trước đây đường Google không kiểm khoá nào — tài khoản LOCKED nhận cookie phiên như thường.
        // Cùng vị ngữ với login/refresh/filter; vế lockedUntil không đổi hành vi thực tế vì filter vốn đã từ chối token
        // của tài khoản đang trong cửa sổ khoá. OAuth2AuthenticationSuccessHandler dịch lỗi này thành ?error=oauth2.
        if (user.isLockedAt(LocalDateTime.now())) {
            AUDIT_LOG.warn("event=LOGIN_DENIED_OAUTH2_ACCOUNT_LOCKED userId={} ip={}", user.getId(), ipAddress);
            authMetrics.recordLoginFailed();
            throw new AppException(ErrorCode.INVALID_CREDENTIALS);
        }

        user.setLastLoginAt(LocalDateTime.now());
        user.setLastLoginIp(ipAddress);
        userService.save(user);

        authMetrics.recordLoginSuccess();
        AUDIT_LOG.info("event=LOGIN_SUCCESS_OAUTH2 userId={} ip={} clientType={}", user.getId(), ipAddress, clientType);

        return createSessionAndGenerateTokens(user, clientType, ipAddress, userAgent);
    }

    // F01-8: token thật (hash khớp) nhưng đã bị revoke từ trước là dấu hiệu reuse — không thể
    // phân biệt "attacker đang dùng bản đánh cắp" với "client cũ chưa cập nhật token mới sau
    // 1 lần rotate", nên xử lý cả 2 như bị đánh cắp: thu hồi TOÀN BỘ session của user + bump
    // sessionVersion để mọi access token đang sống cũng mất hiệu lực ngay, không đợi hết hạn
    // 15 phút. Một hash không tồn tại dưới bất kỳ hình thức nào (token bịa) không khớp gì ở
    // đây, không có tác dụng phụ nào — giữ đúng nguyên tắc không tạo oracle.
    private void detectAndHandleRefreshTokenReuse(String refreshTokenHash, String ipAddress) {
        sessionRepository.findByRefreshTokenHash(refreshTokenHash).ifPresent(reusedSession -> {
            String userId = reusedSession.getUserId();
            userService.findById(userId).ifPresent(user -> {
                user.setSessionVersion(user.getSessionVersion() + 1);
                userService.save(user);
            });
            // r3-final: a stolen admin token chain also ends the impersonations that admin started.
            endEverySignInOf(userId, LocalDateTime.now());
            authMetrics.recordRefreshTokenReuse();
            AUDIT_LOG.warn("event=REFRESH_TOKEN_REUSE userId={} ip={}", userId, ipAddress);
        });
    }

    /** A real sign-in (password, Google, password change): a new session family. */
    private AuthResponse createSessionAndGenerateTokens(User user, ClientType clientType, String ipAddress, String userAgent) {
        return createSessionAndGenerateTokens(user, clientType, ipAddress, userAgent, null, newSignIn(LocalDateTime.now(clock)));
    }

    /** {@code impersonatorId} is non-null only when rotating an impersonation session (see {@link #refresh}). */
    private AuthResponse createSessionAndGenerateTokens(User user, ClientType clientType, String ipAddress, String userAgent,
                                                        String impersonatorId, SignIn signIn) {
        IssuedSession issued = issueSession(user, clientType, ipAddress, userAgent, impersonatorId, signIn);
        String accessToken = issued.accessToken();
        String rawRefreshToken = issued.rawRefreshToken();

        UserResponse userDto = UserResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .displayName(user.getDisplayName())
                .role(user.getRole())
                .emailVerified(user.getEmailVerified())
                .avatarUrl(user.getAvatarUrl())
                .build();

        return AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(rawRefreshToken)
                .expiresIn(jwtUtil.getAccessTokenExpirationMs() / 1000)
                .user(userDto)
                .build();
    }

    // ---- QA VQ-08 / VQ-09 — the sign-in behind a session row (V77) ---------------------------------------------------------

    /**
     * The sign-in a session row belongs to, copied unchanged onto every row rotation creates from it: {@code familyId} is the
     * access token's {@code sid}, {@code authenticatedAt} the real login, {@code absoluteExpiresAt} the hard end.
     */
    private record SignIn(String familyId, LocalDateTime authenticatedAt, LocalDateTime absoluteExpiresAt) {
    }

    private record IssuedSession(String rawRefreshToken, String accessToken) {
    }

    private Duration absoluteSessionLifetime() {
        return Duration.ofDays(absoluteSessionDays);
    }

    private SignIn newSignIn(LocalDateTime now) {
        return new SignIn(UUID.randomUUID().toString(), now, now.plus(absoluteSessionLifetime()));
    }

    /**
     * The sign-in of a stored row. A row written before V77 has none of the columns (owner decision 2026-10-09): its
     * {@code createdAt} is the login time, so it ends at most {@code absolute-session-days} after it; its own id names the family
     * from its first rotation on; and a pre-V77 impersonation row may not outlive the expiry it already has.
     */
    private SignIn signInOf(Session session) {
        LocalDateTime authenticatedAt = session.rootAuthenticatedAt();
        LocalDateTime hardEnd = session.getAbsoluteExpiresAt();
        if (hardEnd == null) {
            hardEnd = authenticatedAt.plus(absoluteSessionLifetime());
            if (session.getImpersonatorId() != null && session.getExpiresAt() != null && session.getExpiresAt().isBefore(hardEnd)) {
                hardEnd = session.getExpiresAt();
            }
        }
        String familyId = session.getFamilyId() != null ? session.getFamilyId()
                : session.getId() != null ? session.getId() : UUID.randomUUID().toString();
        return new SignIn(familyId, authenticatedAt, hardEnd);
    }

    /**
     * Stores one session row of {@code signIn} and signs its access token. The refresh window slides
     * ({@code app.jwt.refresh-token-expiration-ms} from now) but never past the sign-in's hard end, and the access token carries
     * the sign-in as {@code sid} and never outlives the row.
     */
    private IssuedSession issueSession(User user, ClientType clientType, String ipAddress, String userAgent,
                                       String impersonatorId, SignIn signIn) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime slidingEnd = now.plus(Duration.ofMillis(jwtUtil.getRefreshTokenExpirationMs()));
        LocalDateTime expiresAt = slidingEnd.isAfter(signIn.absoluteExpiresAt()) ? signIn.absoluteExpiresAt() : slidingEnd;

        String rawRefreshToken = jwtUtil.generateRandomRefreshToken();
        Session session = Session.builder()
                .userId(user.getId())
                .clientType(clientType)
                .refreshTokenHash(jwtUtil.hashToken(rawRefreshToken))
                .ipAddress(ipAddress)
                .userAgent(userAgent)
                .createdAt(now)
                .expiresAt(expiresAt)
                .impersonatorId(impersonatorId)
                .familyId(signIn.familyId())
                .authenticatedAt(signIn.authenticatedAt())
                .absoluteExpiresAt(signIn.absoluteExpiresAt())
                .build();
        sessionRepository.save(session);

        String accessToken = jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion(),
                null, impersonatorId, signIn.familyId(), expiresAt.atZone(clock.getZone()).toInstant());
        return new IssuedSession(rawRefreshToken, accessToken);
    }

    private void validatePasswordPolicy(String password) {
        if (password == null || password.length() < 8) {
            throw new AppException(ErrorCode.PASSWORD_POLICY_VIOLATION);
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_PASSWORD_BYTES) {
            log.debug("Password exceeds BCrypt's 72-byte limit");
            throw new AppException(ErrorCode.PASSWORD_POLICY_VIOLATION);
        }
        if (!PASSWORD_PATTERN.matcher(password).matches()) {
            log.debug("Password fails strength complexity check");
            throw new AppException(ErrorCode.PASSWORD_POLICY_VIOLATION);
        }
        if (PASSWORD_BLACKLIST.contains(password)) {
            log.debug("Password fails blacklist check");
            throw new AppException(ErrorCode.PASSWORD_POLICY_VIOLATION);
        }
    }

    private String generate6DigitOtp() {
        SecureRandom random = new SecureRandom();
        int num = 100000 + random.nextInt(900000);
        return String.valueOf(num);
    }

    @Override
    @Transactional(noRollbackFor = AppException.class)
    public AuthResponse impersonate(String targetUserId, String impersonatorId, String ipAddress, String impersonatorSessionId) {
        if (targetUserId == null || targetUserId.equals(impersonatorId)) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }

        // ⚠️ GUARD NGƯỜI GỌI ĐỨNG TRƯỚC MỌI LƯỢT ĐỌC TARGET — thứ tự này là bảo mật, không phải
        // sở thích. Đảo lại thì người KHÔNG phải admin vẫn phân biệt được "id có thật" (403) với
        // "id không có thật" (404), tức endpoint thành một máy dò sự tồn tại của tài khoản.
        //
        // Chốt 2026-09-07 qua AskUserQuestion: CHỈ `UserRole.ADMIN`. Guard đặt ở service chứ không
        // phải `@PreAuthorize` trên controller vì hai lý do: (1) toàn repo chưa có một
        // `@PreAuthorize` nào — phân quyền luôn nằm ở service (`verifyAccess`, `AnalyticsCallerGuard`),
        // và (2) guard ở controller thì mọi caller nội bộ về sau đi vòng qua được.
        // ⚠️ `hasRole('SUPER_ADMIN')` mà TODO cũ gợi ý KHÔNG dùng được: không có role đó
        // (`UserRole` = ADMIN · USER · AGENCY_ADMIN · LOCKED · CLIENT).
        User impersonator = userService.findById(impersonatorId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (impersonator.getRole() != UserRole.ADMIN) {
            AUDIT_LOG.warn("event=IMPERSONATE_DENIED impersonatorId={} targetUserId={} reason=not_admin",
                    impersonatorId, targetUserId);
            throw new AppException(ErrorCode.IMPERSONATE_NOT_ALLOWED);
        }

        User targetUser = userService.findById(targetUserId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // Ô "Xác thực trạng thái" của checklist P5 Giai đoạn B. Hai vế, vì khoá có HAI dạng độc lập
        // trong hệ này: role `LOCKED` (khoá thủ công, vĩnh viễn) và `lockedUntil` (khoá tạm do sai
        // mật khẩu nhiều lần — cùng vị ngữ `CustomUserDetails.isAccountNonLocked` đang dùng).
        // Thiếu vế nào thì admin cấp được token cho một tài khoản mà chính chủ đang không vào được.
        //
        // AF E1 (AF-14, D-AF-18): đích là ADMIN bị chặn riêng ngay dưới (IMPERSONATE_TARGET_ADMIN, 403) — hệ cũ impersonation-actions.ts:98.
        // Nhờ chốt đó SystemAdminGuard không cần (và không có) nhánh impersonatorId.
        if (targetUser.isLockedAt(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.IMPERSONATE_TARGET_INVALID);
        }

        // No admin-on-admin: it hands one admin another's full powers, and from inside that session they
        // could impersonate a third account with the original admin's id gone from the token.
        if (targetUser.getRole() == UserRole.ADMIN) {
            AUDIT_LOG.warn("event=IMPERSONATE_DENIED impersonatorId={} targetUserId={} reason=target_is_admin",
                    impersonatorId, targetUserId);
            throw new AppException(ErrorCode.IMPERSONATE_TARGET_ADMIN);
        }

        // A session of its own (so it can be refreshed and reverted), carrying the impersonator so refresh re-issues the claim.
        // QA VQ-08/VQ-09: it is a sign-in of its own (own `sid`, ended by logout or revert), whose hard end is its original
        // 7 days — clipped to the admin's own sign-in, whose real login time it inherits — so neither rotation nor
        // impersonate + revert ever stretches a session.
        LocalDateTime now = LocalDateTime.now(clock);
        SignIn adminSignIn = adminSignIn(impersonatorId, impersonatorSessionId, now);
        LocalDateTime ownEnd = now.plus(IMPERSONATION_LIFETIME);
        LocalDateTime hardEnd = ownEnd.isBefore(adminSignIn.absoluteExpiresAt()) ? ownEnd : adminSignIn.absoluteExpiresAt();
        if (!now.isBefore(hardEnd)) {
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }
        IssuedSession issued = issueSession(targetUser, ClientType.WEB, ipAddress, "Impersonation", impersonatorId,
                new SignIn(UUID.randomUUID().toString(), adminSignIn.authenticatedAt(), hardEnd));
        String accessToken = issued.accessToken();
        String refreshToken = issued.rawRefreshToken();

        // r3-final — the response replaces this browser's cookies, so the admin's own sign-in the call came from (the access
        // token's `sid`) ends here. Before, nothing ended it: revert starts a NEW admin sign-in and logout ends only that one,
        // so the first one's refresh token stayed good up to the 30-day cap after the admin logged out. Revert rebuilds the
        // admin's sign-in from the real login time the impersonation row carries, so the absolute cap is unchanged.
        if (impersonatorSessionId != null) {
            sessionRepository.revokeFamilyOfUser(impersonatorSessionId, impersonatorId, now);
        }

        // ⚠️ THỨ TỰ THAM SỐ: (workspaceId, profileId, actorUserId, action, targetType, targetId).
        // Lượt P5 đầu tiên truyền `action` vào ô ĐẦU TIÊN, tức ghi `workspaceId = "IMPERSONATE_START"`
        // và `action = <uuid của admin>`. Cột `workspaceId` có FK sang `Workspace(id)`, nên mỗi lượt
        // đóng vai THÀNH CÔNG đều chết bằng vi phạm khoá ngoại ⇒ 400. Nói cách khác endpoint này
        // CHƯA TỪNG chạy được trên database thật, và unit test không thấy vì nó `verify(...)` đúng
        // cái thứ tự sai đó. Chỉ một test có DB mới bắt được — xem `ImpersonationIntegrationTest`.
        authAuditPort.record(
            null,               // workspaceId — đóng vai là thao tác cấp hệ thống, không thuộc workspace nào
            null,               // profileId
            impersonatorId,     // actorUserId — admin mới là người THỰC HIỆN, không phải người bị đóng vai
            "IMPERSONATE_START",
            "USER",             // targetType
            targetUserId        // targetId
        );

        return AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .user(UserResponse.fromEntity(targetUser))
                .build();
    }

    /**
     * The admin's own sign-in behind an impersonation: the live row of the family the admin's access token names. A token minted
     * before QA VQ-08 names none — the admin's sign-in then counts from now (such tokens are gone 15 minutes after the deploy).
     */
    private SignIn adminSignIn(String impersonatorId, String impersonatorSessionId, LocalDateTime now) {
        if (impersonatorSessionId != null) {
            Optional<Session> live = sessionRepository.findFirstByFamilyIdAndRevokedAtIsNullOrderByCreatedAtDesc(impersonatorSessionId)
                    .filter(s -> impersonatorId.equals(s.getUserId()));
            if (live.isPresent()) {
                return signInOf(live.get());
            }
        }
        return newSignIn(now);
    }

    /**
     * P5 MỤC 5 (2026-09-08) — {@code rawImpersonationRefreshToken} là refresh token của CHÍNH phiên
     * đóng vai đang được thoát ra (đọc từ cookie của request gọi {@code /impersonate/revert}, controller
     * truyền xuống tường minh — cùng khuôn {@link #logout}, KHÔNG đọc {@code SecurityContextHolder} ở
     * đây). Thu hồi nó TRƯỚC KHI cấp token mới cho admin.
     *
     * <p>⚠️ <b>Trước lượt vá này hàm không nhận tham số đó và không thu hồi gì cả</b> — session của
     * NẠN NHÂN (tạo ở {@link #impersonate}, {@code userId = targetUserId}) tiếp tục sống đủ 7 ngày sau
     * khi admin đã "thoát vai": ai giữ được refresh token đó (log truy cập, một tab chưa đóng) vẫn
     * refresh ra access token mới mang danh nạn nhân, vô thời hạn tới khi hết 7 ngày.
     */
    @Override
    // noRollbackFor: the admin's own sign-in may already be past its hard end (VQ-09) — the impersonation is still ended and
    // stays ended, and the admin is told to sign in again.
    @Transactional(noRollbackFor = AppException.class)
    public AuthResponse revertImpersonation(String impersonatorId, String rawImpersonationRefreshToken, String ipAddress,
                                            String impersonationSessionId) {
        User adminUser = userService.findById(impersonatorId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        LocalDateTime now = LocalDateTime.now(clock);

        // Thu hồi phiên đóng vai — cùng khuôn `logout()`: refresh token là thứ DUY NHẤT định danh
        // được đúng session cần đóng (không đọc SecurityContext, không revoke "một session bất kỳ"
        // của nạn nhân — nạn nhân có thể có phiên ĐĂNG NHẬP THẬT khác đang sống song song, không được
        // đụng vào). Thiếu cookie thì không có gì để thu hồi — im lặng bỏ qua vế này, không chặn admin
        // thoát vai (cookie luôn có ở đường thật; chỉ trống khi gọi tay/test thiếu nó).
        // QA VQ-08: the impersonation access token's own `sid` names the session too (only an impersonation by THIS admin), and
        // the whole sign-in is ended, so a copied impersonation token stops working at the revert, not 15 minutes later.
        Session byCookie = null;
        if (rawImpersonationRefreshToken != null && !rawImpersonationRefreshToken.isBlank()) {
            byCookie = sessionRepository.findByRefreshTokenHashAndRevokedAtIsNull(jwtUtil.hashToken(rawImpersonationRefreshToken))
                    .orElse(null);
        }
        Session bySid = null;
        if (impersonationSessionId != null && (byCookie == null || !impersonationSessionId.equals(byCookie.getFamilyId()))) {
            bySid = sessionRepository.findFirstByFamilyIdAndRevokedAtIsNullOrderByCreatedAtDesc(impersonationSessionId)
                    .filter(s -> impersonatorId.equals(s.getImpersonatorId()))
                    .orElse(null);
        }
        // VQ-09: the admin's real login time rode along on the impersonation session — the admin's new session keeps it.
        LocalDateTime adminAuthenticatedAt = null;
        for (Session impersonationSession : new Session[]{byCookie, bySid}) {
            if (impersonationSession == null) {
                continue;
            }
            if (adminAuthenticatedAt == null) {
                adminAuthenticatedAt = impersonationSession.rootAuthenticatedAt();
            }
            endSignIn(impersonationSession, now);
            AUDIT_LOG.info("event=SESSION_REVOKE_IMPERSONATION userId={} sessionId={} impersonatorId={}",
                    impersonationSession.getUserId(), impersonationSession.getId(), impersonatorId);
        }
        if (byCookie == null && bySid == null) {
            AUDIT_LOG.info("event=SESSION_REVOKE_IMPERSONATION_NOOP reason=no_live_session impersonatorId={}", impersonatorId);
            adminAuthenticatedAt = now;
        }

        SignIn adminSignIn = new SignIn(UUID.randomUUID().toString(), adminAuthenticatedAt,
                adminAuthenticatedAt.plus(absoluteSessionLifetime()));
        if (!now.isBefore(adminSignIn.absoluteExpiresAt())) {
            AUDIT_LOG.info("event=IMPERSONATE_REVERT_DENIED_ABSOLUTE_CAP impersonatorId={} ip={}", impersonatorId, ipAddress);
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }
        IssuedSession issued = issueSession(adminUser, ClientType.WEB, ipAddress, "Revert Impersonation", null, adminSignIn);
        String accessToken = issued.accessToken();
        String refreshToken = issued.rawRefreshToken();

        // Cùng lỗi thứ tự như `IMPERSONATE_START` phía trên — xem giải thích ở đó.
        authAuditPort.record(
            null,               // workspaceId
            null,               // profileId
            impersonatorId,     // actorUserId
            "IMPERSONATE_END",
            "USER",             // targetType
            impersonatorId      // targetId — quay về chính admin
        );

        return AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .user(UserResponse.fromEntity(adminUser))
                .build();
    }
}