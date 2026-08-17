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
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.dto.response.UserResponse;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.service.UserService;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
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
        boolean isLocked = false;
        if (user != null && user.getLockedUntil() != null) {
            if (user.getLockedUntil().isAfter(LocalDateTime.now())) {
                isLocked = true;
            } else {
                user.setLockedUntil(null);
                user.setFailedLoginAttempts(0);
            }
        }

        // Luôn chạy đúng 1 lần bcrypt.matches(), kể cả khi user không tồn tại, không có
        // password (OAuth-only), hoặc đang bị khóa — để thời gian phản hồi không tiết lộ
        // việc email có tồn tại hay không, hay tài khoản có đang bị lock hay không
        // (timing attack + error-code enumeration).
        String hashToCompare = (user != null && user.getPassword() != null)
                ? user.getPassword()
                : DUMMY_PASSWORD_HASH;
        boolean passwordMatches = passwordEncoder.matches(request.getPassword(), hashToCompare);
        boolean credentialsValid = (user != null && user.getPassword() != null && passwordMatches && !isLocked);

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
            if (user != null) {
                int failed = user.getFailedLoginAttempts() + 1;
                user.setFailedLoginAttempts(failed);
                if (failed >= 5) {
                    user.setLockedUntil(LocalDateTime.now().plusMinutes(15));
                    authMetrics.recordAccountLocked();
                    AUDIT_LOG.warn("event=ACCOUNT_LOCKED userId={} ip={}", user.getId(), ipAddress);
                }
                userService.save(user);
            }

            loginAttemptRepository.save(LoginAttempt.builder()
                    .userId(user != null ? user.getId() : null)
                    .emailTried(emailOrUsername)
                    .ipAddress(ipAddress)
                    .userAgent(userAgent)
                    .success(false)
                    .failReason("Invalid credentials")
                    .build());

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

        if (!session.isValid()) {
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
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(LocalDateTime.now())) {
            session.setRevokedAt(LocalDateTime.now());
            sessionRepository.save(session);
            AUDIT_LOG.warn("event=REFRESH_DENIED_ACCOUNT_LOCKED userId={} ip={}", user.getId(), ipAddress);
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }

        // Rotate refresh token: revoke current session
        session.setRevokedAt(LocalDateTime.now());
        sessionRepository.save(session);

        // Issue new session and tokens
        return createSessionAndGenerateTokens(user, clientType, ipAddress, userAgent);
    }

    @Override
    @Transactional
    public void logout(String rawRefreshToken, String userId) {
        // Refresh token là thứ DUY NHẤT định danh được session của đúng thiết bị đang gọi.
        // Trước đây còn một nhánh fallback theo userId dùng findByUserIdAndRevokedAtIsNull()
        // .findFirst() — query không có ORDER BY nên nó revoke một session BẤT KỲ: logout ở
        // máy A đá session của máy B, còn session của A vẫn sống. Ai muốn dọn sạch mọi thiết
        // bị thì đã có logoutAllDevices(); logout không kèm refresh token thì không có gì để
        // revoke, và im lặng revoke bừa tệ hơn hẳn không revoke.
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            AUDIT_LOG.info("event=SESSION_REVOKE_NOOP reason=no_refresh_token userId={}", userId);
            return;
        }

        String hash = jwtUtil.hashToken(rawRefreshToken);
        sessionRepository.findByRefreshTokenHashAndRevokedAtIsNull(hash)
                .ifPresent(session -> {
                    session.setRevokedAt(LocalDateTime.now());
                    sessionRepository.save(session);
                    AUDIT_LOG.info("event=SESSION_REVOKE userId={} sessionId={}", session.getUserId(), session.getId());
                });
    }

    @Override
    @Transactional
    public void logoutAllDevices(String userId) {
        User user = userService.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // Increment sessionVersion to instantly invalidate all JWT tokens
        user.setSessionVersion(user.getSessionVersion() + 1);
        userService.save(user);

        // Revoke all sessions in DB
        sessionRepository.revokeAllByUserId(userId, LocalDateTime.now());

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

        User savedUser = userService.save(user);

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

        String verifyUrl = baseUrl + "/api/auth/verify-email?token=" + rawToken;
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

        if (token.isExpired()) {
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

        userService.findByEmail(email).ifPresent(user -> {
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
        });
        // Note: Generic response prevents email enumeration attacks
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

        if (exchangeToken.isExpired()) {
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

        sessionRepository.revokeAllByUserId(user.getId(), LocalDateTime.now());

        // Send alert notification
        emailService.sendPasswordChangedNotification(user.getEmail());

        AUDIT_LOG.info("event=PASSWORD_RESET userId={} ip=unknown", user.getId()); // Without HttpServletRequest, IP is unknown here unless passed from controller
    }

    @Override
    @Transactional
    public AuthResponse loginWithOAuth2(String userId, ClientType clientType, String ipAddress, String userAgent) {
        User user = userService.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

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
            sessionRepository.revokeAllByUserId(userId, LocalDateTime.now());
            authMetrics.recordRefreshTokenReuse();
            AUDIT_LOG.warn("event=REFRESH_TOKEN_REUSE userId={} ip={}", userId, ipAddress);
        });
    }

    private AuthResponse createSessionAndGenerateTokens(User user, ClientType clientType, String ipAddress, String userAgent) {
        String rawRefreshToken = jwtUtil.generateRandomRefreshToken();
        String refreshTokenHash = jwtUtil.hashToken(rawRefreshToken);

        Session session = Session.builder()
                .userId(user.getId())
                .clientType(clientType)
                .refreshTokenHash(refreshTokenHash)
                .ipAddress(ipAddress)
                .userAgent(userAgent)
                .expiresAt(LocalDateTime.now().plusNanos(jwtUtil.getRefreshTokenExpirationMs() * 1_000_000))
                .build();

        sessionRepository.save(session);

        String accessToken = jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());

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
}