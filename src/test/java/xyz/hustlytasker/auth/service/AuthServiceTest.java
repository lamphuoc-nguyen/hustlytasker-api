package xyz.hustlytasker.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import xyz.hustlytasker.auth.dto.request.ChangePasswordRequest;
import xyz.hustlytasker.auth.dto.request.ForgotPasswordRequest;
import xyz.hustlytasker.auth.dto.request.LoginRequest;
import xyz.hustlytasker.auth.dto.request.ResetPasswordRequest;
import xyz.hustlytasker.auth.dto.request.SignupRequest;
import xyz.hustlytasker.auth.dto.request.VerifyOtpRequest;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.dto.response.VerifyOtpResponse;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.entity.EmailVerificationToken;
import xyz.hustlytasker.auth.entity.PasswordResetOTP;
import xyz.hustlytasker.auth.entity.Session;
import xyz.hustlytasker.auth.repository.*;
import xyz.hustlytasker.auth.service.impl.AuthServiceImpl;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.service.UserService;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserService userService;
    @Mock
    private SessionRepository sessionRepository;
    @Mock
    private LoginAttemptRepository loginAttemptRepository;
    @Mock
    private PasswordResetOTPRepository passwordResetOTPRepository;
    @Mock
    private EmailVerificationTokenRepository emailVerificationTokenRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private JwtUtil jwtUtil;
    @Mock
    private RateLimitService rateLimitService;
    @Mock
    private EmailService emailService;
    @Mock
    private AuthMetrics authMetrics;
    @Mock
    private xyz.hustlytasker.common.audit.AuditPort authAuditPort; // OC D11: port chung
    @Mock
    private java.time.Clock clock;

    @InjectMocks
    private AuthServiceImpl authService;

    private User testUser;

    @BeforeEach
    void setUp() {
        // lenient: chỉ impersonate/revertImpersonation chạm Clock (P5 MỤC 4 — xem AuthServiceImpl);
        // phần lớn test khác không gọi tới nên strict stub sẽ đánh dấu "unnecessary" nếu không nới.
        // Hành vi = Clock.systemDefaultZone() thật (đúng bean ClockConfig cấp ở production), để không
        // phải sửa lại các mốc thời gian tương đối (LocalDateTime.now().plusMinutes(...)) mà các test
        // khoá tài khoản bên dưới đã viết sẵn.
        org.mockito.Mockito.lenient().when(clock.instant()).thenAnswer(inv -> java.time.Instant.now());
        org.mockito.Mockito.lenient().when(clock.getZone()).thenReturn(java.time.ZoneId.systemDefault());

        testUser = User.builder()
                .id("user-uuid-1")
                .username("testuser")
                .email("test@example.com")
                .password("encoded_password")
                .role(UserRole.USER)
                .failedLoginAttempts(0)
                .sessionVersion(0)
                .emailVerified(true)
                .build();
    }

    @Test
    void shouldLoginSuccessfullyForValidCredentials() {
        LoginRequest request = new LoginRequest("test@example.com", "Password123!");

        when(rateLimitService.isLoginIpAllowed(any())).thenReturn(true);
        when(userService.findByEmail("test@example.com")).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches("Password123!", "encoded_password")).thenReturn(true);
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("raw_refresh_token");
        when(jwtUtil.hashToken("raw_refresh_token")).thenReturn("hashed_refresh_token");
        when(jwtUtil.generateAccessToken(any(), any(), any(), any(), any(), any(), any())).thenReturn("access_jwt_token");
        when(jwtUtil.getAccessTokenExpirationMs()).thenReturn(900000L);
        when(jwtUtil.getRefreshTokenExpirationMs()).thenReturn(604800000L);

        AuthResponse response = authService.login(request, ClientType.WEB, "127.0.0.1", "Mozilla");

        assertNotNull(response);
        assertEquals("access_jwt_token", response.getAccessToken());
        assertEquals("raw_refresh_token", response.getRefreshToken());
        verify(userService, times(1)).save(testUser);
        verify(sessionRepository, times(1)).save(any());
    }

    // OC B7 (Q-OC-7 = c): thay shouldLockAccountAfter5FailedAttempts — khoá không còn đọc bộ đếm vĩnh viễn
    // failedLoginAttempts mà đếm LoginAttempt trong cửa sổ 15 phút; hành vi đầu-cuối ghim ở LoginLockoutWindowIntegrationTest.
    @Test
    void shouldLockAccountWhenTheAccountWideWindowReachesTwentyFailures() {
        LoginRequest request = new LoginRequest("test@example.com", "WrongPass!");

        when(rateLimitService.isLoginIpAllowed(any())).thenReturn(true);
        when(userService.findByEmail("test@example.com")).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches("WrongPass!", "encoded_password")).thenReturn(false);
        when(loginAttemptRepository.countFailuresFromIpSince(eq("user-uuid-1"), eq("127.0.0.1"), eq("Invalid credentials"), any()))
                .thenReturn(1L);
        when(loginAttemptRepository.countFailuresSince(eq("user-uuid-1"), eq("Invalid credentials"), any())).thenReturn(20L);

        AppException exception = assertThrows(AppException.class, () ->
                authService.login(request, ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.INVALID_CREDENTIALS, exception.getErrorCode());
        assertNotNull(testUser.getLockedUntil());
        verify(authMetrics, times(1)).recordAccountLocked();
    }

    @Test
    void shouldRefuseTheCorrectPasswordFromAnIpThatReachedFiveFailuresWithoutLockingTheAccount() {
        LoginRequest request = new LoginRequest("test@example.com", "Password123!");

        when(rateLimitService.isLoginIpAllowed(any())).thenReturn(true);
        when(userService.findByEmail("test@example.com")).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches("Password123!", "encoded_password")).thenReturn(true);
        when(loginAttemptRepository.countFailuresFromIpSince(eq("user-uuid-1"), eq("127.0.0.1"), eq("Invalid credentials"), any()))
                .thenReturn(5L);

        AppException exception = assertThrows(AppException.class, () ->
                authService.login(request, ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.INVALID_CREDENTIALS, exception.getErrorCode());
        // Bcrypt vẫn chạy — cùng lý do chống timing như nhánh khoá.
        verify(passwordEncoder, times(1)).matches(any(), any());
        assertNull(testUser.getLockedUntil());
        verify(sessionRepository, never()).save(any());
        verify(loginAttemptRepository, never()).countFailuresSince(any(), any(), any());
    }

    @Test
    void shouldReturnGenericErrorWhenAccountIsLocked() {
        // Account bị khoá phải trả về CÙNG error code với sai password (INVALID_CREDENTIALS),
        // không dùng ACCOUNT_LOCKED riêng — tránh error code trở thành oracle xác nhận tài
        // khoản tồn tại và đang bị khoá. Xem giải thích trong AuthServiceImpl.login().
        LoginRequest request = new LoginRequest("test@example.com", "Password123!");
        testUser.setLockedUntil(LocalDateTime.now().plusMinutes(10));

        when(rateLimitService.isLoginIpAllowed(any())).thenReturn(true);
        when(userService.findByEmail("test@example.com")).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches(any(), any())).thenReturn(false);

        AppException exception = assertThrows(AppException.class, () ->
                authService.login(request, ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.INVALID_CREDENTIALS, exception.getErrorCode());
        // Bcrypt vẫn phải được gọi kể cả khi đã biết tài khoản bị khoá — giữ thời gian
        // phản hồi đồng đều với case sai password, chống timing attack.
        verify(passwordEncoder, times(1)).matches(any(), any());
        // Lý do khoá vẫn phải được ghi lại nội bộ dù client chỉ thấy lỗi chung chung —
        // đây là phần bù đắp cho việc giấu thông tin khỏi client.
        verify(loginAttemptRepository, times(1)).save(argThat(attempt ->
                "Account locked".equals(attempt.getFailReason()) && !attempt.getSuccess()));
    }

    // ---------------------------------------------------------------------------------
    // logout — F01-2
    // ---------------------------------------------------------------------------------

    @Test
    void logoutShouldRevokeOnlyTheSessionMatchingTheRefreshToken() {
        Session callerSession = activeSession("session-A", "hash_A");

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNull("hash_A"))
                .thenReturn(Optional.of(callerSession));

        authService.logout("raw_refresh_A", testUser.getId());

        assertNotNull(callerSession.getRevokedAt());
        // Đúng 1 lệnh save: trước đây nhánh fallback theo userId revoke thêm một session
        // BẤT KỲ nữa (query không ORDER BY), tức logout ở máy A đá luôn session máy B.
        verify(sessionRepository, times(1)).save(callerSession);
        verifyNoMoreInteractions(sessionRepository);
    }

    @Test
    void logoutWithoutRefreshTokenShouldRevokeNothing() {
        // Không có refresh token thì không có cách nào xác định session của đúng thiết bị
        // đang gọi — không revoke gì cả, thay vì đoán bừa. Dọn sạch mọi thiết bị là việc
        // của logoutAllDevices().
        authService.logout(null, testUser.getId());

        verifyNoInteractions(sessionRepository);
    }

    // ---------------------------------------------------------------------------------
    // refresh — F01-3
    // ---------------------------------------------------------------------------------

    @Test
    void refreshShouldBeRejectedAndSessionRevokedWhenAccountIsLocked() {
        Session session = activeSession("session-A", "hash_A");
        testUser.setLockedUntil(LocalDateTime.now().plusMinutes(15));

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_A"))
                .thenReturn(Optional.of(session));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));

        AppException exception = assertThrows(AppException.class, () ->
                authService.refresh("raw_refresh_A", ClientType.WEB, "127.0.0.1", "Mozilla"));

        // Generic, không phải ACCOUNT_LOCKED — cùng lý do chống oracle như login().
        assertEquals(ErrorCode.INVALID_TOKEN, exception.getErrorCode());
        // Session bị revoke luôn, để lần refresh sau không phải chặn lại từ đầu. Chỗ này
        // chỉ persist được nhờ noRollbackFor = AppException trên refresh().
        assertNotNull(session.getRevokedAt());
        // Và tuyệt đối không phát token mới — đây chính là đường vòng qua khoá tài khoản.
        verify(jwtUtil, never()).generateRandomRefreshToken();
        verify(jwtUtil, never()).generateAccessToken(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void refreshShouldRotateTokensForUnlockedAccount() {
        Session session = activeSession("session-A", "hash_A");

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_A"))
                .thenReturn(Optional.of(session));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("raw_refresh_B");
        when(jwtUtil.hashToken("raw_refresh_B")).thenReturn("hash_B");
        when(jwtUtil.generateAccessToken(any(), any(), any(), any(), any(), any(), any())).thenReturn("access_jwt_token");
        when(jwtUtil.getAccessTokenExpirationMs()).thenReturn(900000L);
        when(jwtUtil.getRefreshTokenExpirationMs()).thenReturn(604800000L);

        AuthResponse response = authService.refresh("raw_refresh_A", ClientType.WEB, "127.0.0.1", "Mozilla");

        assertEquals("raw_refresh_B", response.getRefreshToken());
        assertEquals("access_jwt_token", response.getAccessToken());
        // Rotation: session cũ phải bị revoke, session mới được tạo.
        assertNotNull(session.getRevokedAt());
        verify(sessionRepository, times(2)).save(any());
    }

    // ---------------------------------------------------------------------------------
    // refresh reuse detection — F01-8
    // ---------------------------------------------------------------------------------

    @Test
    void refreshShouldDetectReuseAndRevokeAllSessionsWhenTokenWasAlreadyRotated() {
        // hash khớp 1 session THẬT nhưng đã revoked trước đó (đã rotate) — dấu hiệu reuse,
        // không phải token bịa. findByRefreshTokenHashAndRevokedAtIsNullForUpdate không thấy gì
        // (session đã revoked), nhưng findByRefreshTokenHash (không lọc revokedAt) thấy được.
        Session rotatedSession = activeSession("session-A", "hash_A");
        rotatedSession.setRevokedAt(LocalDateTime.now().minusMinutes(5));
        testUser.setSessionVersion(3);

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_A"))
                .thenReturn(Optional.empty());
        when(sessionRepository.findByRefreshTokenHash("hash_A")).thenReturn(Optional.of(rotatedSession));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));

        AppException exception = assertThrows(AppException.class, () ->
                authService.refresh("raw_refresh_A", ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.INVALID_TOKEN, exception.getErrorCode());
        // Cả family bị thu hồi + sessionVersion tăng, để mọi access token đang sống cũng mất
        // hiệu lực ngay thay vì đợi hết hạn 15 phút.
        assertEquals(4, testUser.getSessionVersion());
        verify(userService, times(1)).save(testUser);
        verify(sessionRepository, times(2)).revokeAllByUserId(eq(testUser.getId()), any());  // r3-final: twice — a refresh committing meanwhile (see AuthServiceImpl.endEverySignInOf)
        verify(authMetrics, times(1)).recordRefreshTokenReuse();
        verify(jwtUtil, never()).generateRandomRefreshToken();
        verify(jwtUtil, never()).generateAccessToken(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void refreshShouldNotRevokeAnythingForACompletelyUnknownToken() {
        // Token bịa (không khớp session nào, kể cả không lọc revokedAt) — không có tác dụng
        // phụ nào, giữ đúng nguyên tắc không tạo oracle phân biệt "token bịa" vs "reuse thật".
        when(jwtUtil.hashToken("raw_fabricated")).thenReturn("hash_fabricated");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_fabricated"))
                .thenReturn(Optional.empty());
        when(sessionRepository.findByRefreshTokenHash("hash_fabricated")).thenReturn(Optional.empty());

        AppException exception = assertThrows(AppException.class, () ->
                authService.refresh("raw_fabricated", ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.INVALID_TOKEN, exception.getErrorCode());
        verify(sessionRepository, never()).revokeAllByUserId(any(), any());
        verify(userService, never()).save(any());
        verify(authMetrics, never()).recordRefreshTokenReuse();
    }

    // ---------------------------------------------------------------------------------
    // verifyEmail — F01-6 (purpose filter)
    // ---------------------------------------------------------------------------------

    @Test
    void verifyEmailShouldRejectAResetPurposeTokenAndQueryTheCorrectPurpose() {
        when(jwtUtil.hashToken("raw_token")).thenReturn("hash_token");
        // Token thật tồn tại nhưng với purpose="PASSWORD_RESET" — repository lọc purpose ngay
        // trong query nên trả rỗng khi verifyEmail hỏi bằng purpose="EMAIL_VERIFICATION".
        when(emailVerificationTokenRepository.findByTokenHashAndPurposeAndUsedAtIsNull("hash_token", "EMAIL_VERIFICATION"))
                .thenReturn(Optional.empty());

        AppException exception = assertThrows(AppException.class, () -> authService.verifyEmail("raw_token"));

        assertEquals(ErrorCode.INVALID_TOKEN, exception.getErrorCode());
        verify(emailVerificationTokenRepository, times(1))
                .findByTokenHashAndPurposeAndUsedAtIsNull("hash_token", "EMAIL_VERIFICATION");
    }

    // ---------------------------------------------------------------------------------
    // resetPassword — F01-6 (purpose filter), F01-10 (clear lockout)
    // ---------------------------------------------------------------------------------

    @Test
    void resetPasswordShouldRejectAnEmailVerificationPurposeTokenAndQueryTheCorrectPurpose() {
        ResetPasswordRequest request = ResetPasswordRequest.builder()
                .resetToken("raw_token")
                .newPassword("NewPass1!")
                .build();

        when(jwtUtil.hashToken("raw_token")).thenReturn("hash_token");
        when(emailVerificationTokenRepository.findByTokenHashAndPurposeAndUsedAtIsNull("hash_token", "PASSWORD_RESET"))
                .thenReturn(Optional.empty());

        AppException exception = assertThrows(AppException.class, () -> authService.resetPassword(request));

        assertEquals(ErrorCode.INVALID_TOKEN, exception.getErrorCode());
        verify(emailVerificationTokenRepository, times(1))
                .findByTokenHashAndPurposeAndUsedAtIsNull("hash_token", "PASSWORD_RESET");
    }

    @Test
    void resetPasswordShouldClearLockoutStateOnSuccess() {
        testUser.setLockedUntil(LocalDateTime.now().plusMinutes(10));
        testUser.setFailedLoginAttempts(5);

        ResetPasswordRequest request = ResetPasswordRequest.builder()
                .resetToken("raw_token")
                .newPassword("NewPass1!")
                .build();

        EmailVerificationToken exchangeToken = EmailVerificationToken.builder()
                .id("token-1")
                .userId(testUser.getId())
                .email(testUser.getEmail())
                .tokenHash("hash_token")
                .purpose("PASSWORD_RESET")
                .expiresAt(LocalDateTime.now().plusMinutes(5))
                .build();

        when(jwtUtil.hashToken("raw_token")).thenReturn("hash_token");
        when(emailVerificationTokenRepository.findByTokenHashAndPurposeAndUsedAtIsNull("hash_token", "PASSWORD_RESET"))
                .thenReturn(Optional.of(exchangeToken));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches(eq("NewPass1!"), any())).thenReturn(false);
        when(passwordEncoder.encode("NewPass1!")).thenReturn("new_encoded_password");

        authService.resetPassword(request);

        // Chứng minh được quyền sở hữu email (đã qua OTP + exchange token) đủ mạnh để gỡ khoá
        // do đoán mật khẩu — trước đây thiếu, user vẫn bị khoá thêm 15 phút sau khi đổi
        // mật khẩu thành công.
        assertNull(testUser.getLockedUntil());
        assertEquals(0, testUser.getFailedLoginAttempts());
        verify(userService, times(1)).save(testUser);
        verify(sessionRepository, times(2)).revokeAllByUserId(eq(testUser.getId()), any());  // r3-final: twice — a refresh committing meanwhile (see AuthServiceImpl.endEverySignInOf)
    }

    // ---------------------------------------------------------------------------------
    // forgotPassword — F01-9 (short-circuit)
    // ---------------------------------------------------------------------------------

    @Test
    void forgotPasswordShouldCheckIpRateLimitEvenWhenEmailLimitAlreadyExceeded() {
        // Trước đây "isOtpRequestAllowed(email) || isOtpRequestAllowed(ipAddress)" bỏ qua vế
        // IP khi vế email đã false (short-circuit) — counter Redis theo IP không tăng.
        ForgotPasswordRequest request = ForgotPasswordRequest.builder().email("test@example.com").build();

        when(rateLimitService.isOtpRequestAllowedByEmail("test@example.com")).thenReturn(false);
        when(rateLimitService.isOtpRequestAllowedByIp("127.0.0.1")).thenReturn(true);

        AppException exception = assertThrows(AppException.class, () ->
                authService.forgotPassword(request, "127.0.0.1"));

        assertEquals(ErrorCode.TOO_MANY_REQUESTS, exception.getErrorCode());
        // Cả 2 vế phải được gọi đúng 1 lần bất kể kết quả vế trước — không short-circuit.
        verify(rateLimitService, times(1)).isOtpRequestAllowedByEmail("test@example.com");
        verify(rateLimitService, times(1)).isOtpRequestAllowedByIp("127.0.0.1");
    }

    // ---------------------------------------------------------------------------------
    // password policy — F01-11
    // ---------------------------------------------------------------------------------

    @Test
    void signupShouldAcceptAPassphraseWithPreviouslyForbiddenCharacters() {
        // "Correct-Horse9!" có đủ 4 lookahead (chữ hoa/thường/số/ký tự đặc biệt) NHƯNG cũng
        // chứa dấu gạch ngang — trước đây bị whitelist charset ở cuối regex từ chối thẳng.
        String passphrase = "Correct-Horse9!";
        SignupRequest request = SignupRequest.builder()
                .username("newuser")
                .email("new@example.com")
                .password(passphrase)
                .build();

        when(rateLimitService.isSignupIpAllowed(any())).thenReturn(true);
        when(rateLimitService.isSignupEmailAllowed(any())).thenReturn(true);
        when(userService.findByEmail("new@example.com")).thenReturn(Optional.empty());
        when(userService.findByUsername("newuser")).thenReturn(Optional.empty());
        when(passwordEncoder.encode(passphrase)).thenReturn("encoded");
        when(userService.createUser(any())).thenAnswer(inv -> inv.getArgument(0));
        when(jwtUtil.hashToken(any())).thenReturn("verify_hash");

        assertDoesNotThrow(() -> authService.signup(request, "127.0.0.1", "http://localhost:8080"));

        // QA VQ-35: a new account goes through createUser (normalised e-mail, duplicate -> 1002, race caught at flush).
        verify(userService, times(1)).createUser(any());
    }

    @Test
    void signupShouldRejectPasswordExceeding72Bytes() {
        // 4 ký tự đầu đã thoả mọi lookahead phức tạp; phần còn lại chỉ để vượt quá 72 byte —
        // nếu chặn 72-byte không tồn tại, mật khẩu này lẽ ra phải được chấp nhận.
        String tooLong = "Aa1!" + "x".repeat(70); // 74 ký tự, 74 byte (toàn ASCII)
        SignupRequest request = SignupRequest.builder()
                .username("newuser2")
                .email("new2@example.com")
                .password(tooLong)
                .build();

        when(rateLimitService.isSignupIpAllowed(any())).thenReturn(true);
        when(rateLimitService.isSignupEmailAllowed(any())).thenReturn(true);
        when(userService.findByEmail("new2@example.com")).thenReturn(Optional.empty());
        when(userService.findByUsername("newuser2")).thenReturn(Optional.empty());

        AppException exception = assertThrows(AppException.class, () ->
                authService.signup(request, "127.0.0.1", "http://localhost:8080"));

        assertEquals(ErrorCode.PASSWORD_POLICY_VIOLATION, exception.getErrorCode());
        verify(userService, never()).save(any());
        verify(userService, never()).createUser(any());
    }

    // ---------------------------------------------------------------------------------
    // verifyOtp — F01-12 (mức Mockito: đúng logic, không chứng minh được sống sót qua
    // rollback — phần đó ở testVerifyOtp_AttemptCountAndInvalidationSurviveTheThrownException
    // trong AuthSecurityIntegrationTest, cần transaction thật qua Spring AOP proxy).
    // ---------------------------------------------------------------------------------

    @Test
    void verifyOtpShouldSucceedAndReturnResetTokenForCorrectOtp() {
        VerifyOtpRequest request = VerifyOtpRequest.builder().email("test@example.com").otp("123456").build();
        PasswordResetOTP otp = PasswordResetOTP.builder()
                .id("otp-1")
                .userId(testUser.getId())
                .email("test@example.com")
                .otpHash("correct_hash")
                .attemptCount(0)
                .expiresAt(LocalDateTime.now().plusMinutes(5))
                .build();

        when(passwordResetOTPRepository.findLatestActiveOtpForUpdate(eq("test@example.com"), any()))
                .thenReturn(Optional.of(otp));
        // hashToken() được gọi 2 lần trong đường thành công: 1 lần hash rawOtp để so khớp,
        // 1 lần hash rawResetToken (UUID ngẫu nhiên) cho exchange token — dùng chung 1 stub
        // any() trả về cùng giá trị "correct_hash", khớp luôn với otpHash đã set ở trên.
        when(jwtUtil.hashToken(any())).thenReturn("correct_hash");

        VerifyOtpResponse response = authService.verifyOtp(request);

        assertNotNull(response.getResetToken());
        assertNotNull(otp.getConsumedAt());
        verify(passwordResetOTPRepository, times(1)).save(otp);
        verify(emailVerificationTokenRepository, times(1)).save(argThat(token ->
                "PASSWORD_RESET".equals(token.getPurpose()) && testUser.getId().equals(token.getUserId())));
    }

    @Test
    void verifyOtpShouldIncrementAttemptCountOnWrongOtpWithoutInvalidatingBeforeFifthTry() {
        VerifyOtpRequest request = VerifyOtpRequest.builder().email("test@example.com").otp("000000").build();
        PasswordResetOTP otp = PasswordResetOTP.builder()
                .id("otp-1")
                .userId(testUser.getId())
                .email("test@example.com")
                .otpHash("correct_hash")
                .attemptCount(3)
                .expiresAt(LocalDateTime.now().plusMinutes(5))
                .build();

        when(passwordResetOTPRepository.findLatestActiveOtpForUpdate(eq("test@example.com"), any()))
                .thenReturn(Optional.of(otp));
        when(jwtUtil.hashToken("000000")).thenReturn("wrong_hash");

        AppException exception = assertThrows(AppException.class, () -> authService.verifyOtp(request));

        assertEquals(ErrorCode.INVALID_OTP, exception.getErrorCode());
        assertEquals(4, otp.getAttemptCount());
        assertNull(otp.getInvalidatedAt());
        verify(passwordResetOTPRepository, times(1)).save(otp);
        verify(emailVerificationTokenRepository, never()).save(any());
    }

    @Test
    void verifyOtpShouldInvalidateOnTheFifthWrongAttempt() {
        VerifyOtpRequest request = VerifyOtpRequest.builder().email("test@example.com").otp("000000").build();
        PasswordResetOTP otp = PasswordResetOTP.builder()
                .id("otp-1")
                .userId(testUser.getId())
                .email("test@example.com")
                .otpHash("correct_hash")
                .attemptCount(4)
                .expiresAt(LocalDateTime.now().plusMinutes(5))
                .build();

        when(passwordResetOTPRepository.findLatestActiveOtpForUpdate(eq("test@example.com"), any()))
                .thenReturn(Optional.of(otp));
        when(jwtUtil.hashToken("000000")).thenReturn("wrong_hash");

        assertThrows(AppException.class, () -> authService.verifyOtp(request));

        assertEquals(5, otp.getAttemptCount());
        // Bug đã từng gặp ở login()/refresh() lặp lại đúng dạng ở đây nếu thiếu noRollbackFor:
        // dòng invalidatedAt này bị rollback cùng exception, giới hạn 5 lần thử thành vô nghĩa.
        assertNotNull(otp.getInvalidatedAt());
        verify(passwordResetOTPRepository, times(1)).save(otp);
    }

    private Session activeSession(String id, String refreshTokenHash) {
        return Session.builder()
                .id(id)
                .userId(testUser.getId())
                .refreshTokenHash(refreshTokenHash)
                .clientType(ClientType.WEB)
                .expiresAt(LocalDateTime.now().plusDays(7))
                .build();
    }

    // ===================== P5 · Impersonation =====================
    // Chốt 2026-09-07 qua AskUserQuestion: CHỈ `UserRole.ADMIN` được đóng vai.
    // Trước lượt này endpoint KHÔNG có guard nào — bất kỳ người dùng đã đăng nhập nào cũng lấy được
    // token của bất kỳ tài khoản nào, kể cả OWNER/ADMIN. Ô "Guard Quyền" và "Test Phân quyền" của
    // `P5_IMPERSONATION_CHECKLIST.md` đã đánh `[x]` trong khi cả hai đều không tồn tại.

    private static final String ADMIN_ID = "admin-1";

    private User adminCaller() {
        return User.builder().id(ADMIN_ID).role(UserRole.ADMIN).sessionVersion(1).build();
    }

    @Test
    void impersonate_ShouldGenerateTokensWithImpersonatorId() {
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(jwtUtil.generateAccessToken(eq(testUser.getId()), eq(testUser.getRole().name()), any(), isNull(), eq(ADMIN_ID), any(), any()))
                .thenReturn("imp-access-token");
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("imp-refresh-token");
        when(jwtUtil.hashToken("imp-refresh-token")).thenReturn("imp-refresh-hash");

        AuthResponse response = authService.impersonate(testUser.getId(), ADMIN_ID, "127.0.0.1");

        assertNotNull(response);
        assertEquals("imp-access-token", response.getAccessToken());
        assertEquals("imp-refresh-token", response.getRefreshToken());
        verify(sessionRepository).save(any(Session.class));
        verify(authAuditPort).record(null, null, ADMIN_ID, "IMPERSONATE_START", "USER", testUser.getId());
    }

    @Test
    void impersonate_rejectsCallerWhoIsNotSystemAdmin() {
        User plainMember = User.builder().id("member-1").role(UserRole.USER).sessionVersion(1).build();
        when(userService.findById("member-1")).thenReturn(Optional.of(plainMember));

        AppException exception = assertThrows(AppException.class, () ->
                authService.impersonate(testUser.getId(), "member-1", "127.0.0.1"));

        assertEquals(ErrorCode.IMPERSONATE_NOT_ALLOWED, exception.getErrorCode());
        verify(sessionRepository, never()).save(any(Session.class));
        verify(authAuditPort, never()).record(any(), any(), any(), eq("IMPERSONATE_START"), any(), any());
    }

    @Test
    void impersonate_rejectsAgencyAdmin_becauseOnlySystemAdminWasChosen() {
        // AGENCY_ADMIN là phương án (b) đã bị loại lúc chốt. Test này ghim lựa chọn đó lại: nếu ai
        // đó nới guard sang AGENCY_ADMIN mà không đổi quyết định, dòng này đỏ và bắt họ nói ra.
        User agencyAdmin = User.builder().id("agency-1").role(UserRole.AGENCY_ADMIN).sessionVersion(1).build();
        when(userService.findById("agency-1")).thenReturn(Optional.of(agencyAdmin));

        AppException exception = assertThrows(AppException.class, () ->
                authService.impersonate(testUser.getId(), "agency-1", "127.0.0.1"));

        assertEquals(ErrorCode.IMPERSONATE_NOT_ALLOWED, exception.getErrorCode());
    }

    @Test
    void impersonate_deniesNonAdminWithoutEverLookingUpTheTarget() {
        // Mệnh đề THỨ TỰ, không phải mệnh đề kết quả: guard người gọi phải chạy TRƯỚC lượt đọc
        // target. Đảo hai khối lại thì người không có quyền vẫn phân biệt được "id có thật" (403)
        // với "id không có thật" (404) ⇒ endpoint thành máy dò sự tồn tại của tài khoản.
        User plainMember = User.builder().id("member-1").role(UserRole.USER).sessionVersion(1).build();
        when(userService.findById("member-1")).thenReturn(Optional.of(plainMember));

        assertThrows(AppException.class, () ->
                authService.impersonate("some-victim-id", "member-1", "127.0.0.1"));

        verify(userService, never()).findById("some-victim-id");
    }

    @Test
    void impersonate_rejectsTargetLockedByRole() {
        User lockedTarget = User.builder().id("locked-1").role(UserRole.LOCKED).sessionVersion(1).build();
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(userService.findById("locked-1")).thenReturn(Optional.of(lockedTarget));

        AppException exception = assertThrows(AppException.class, () ->
                authService.impersonate("locked-1", ADMIN_ID, "127.0.0.1"));

        assertEquals(ErrorCode.IMPERSONATE_TARGET_INVALID, exception.getErrorCode());
        verify(sessionRepository, never()).save(any(Session.class));
    }

    @Test
    void impersonate_rejectsTargetInsideTheLockoutWindow() {
        // Vế khoá THỨ HAI, độc lập với role: `lockedUntil` do sai mật khẩu nhiều lần. Thiếu vế này
        // thì admin cấp được token cho một tài khoản mà chính chủ đang không đăng nhập được.
        testUser.setLockedUntil(LocalDateTime.now().plusMinutes(10));
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));

        AppException exception = assertThrows(AppException.class, () ->
                authService.impersonate(testUser.getId(), ADMIN_ID, "127.0.0.1"));

        assertEquals(ErrorCode.IMPERSONATE_TARGET_INVALID, exception.getErrorCode());
    }

    @Test
    void impersonate_allowsTargetWhoseLockoutWindowHasExpired() {
        // Mặt còn lại của test trên — `lockedUntil` trong QUÁ KHỨ không còn là khoá. Không có dòng
        // này thì một guard viết nhầm thành `!= null` vẫn xanh.
        testUser.setLockedUntil(LocalDateTime.now().minusMinutes(1));
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(jwtUtil.generateAccessToken(any(), any(), any(), isNull(), eq(ADMIN_ID), any(), any())).thenReturn("imp-access-token");
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("imp-refresh-token");
        when(jwtUtil.hashToken("imp-refresh-token")).thenReturn("imp-refresh-hash");

        AuthResponse response = authService.impersonate(testUser.getId(), ADMIN_ID, "127.0.0.1");

        assertEquals("imp-access-token", response.getAccessToken());
    }

    @Test
    void impersonate_rejectsAnotherSystemAdmin() {
        User otherAdmin = User.builder().id("admin-2").role(UserRole.ADMIN).sessionVersion(1).build();
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(userService.findById("admin-2")).thenReturn(Optional.of(otherAdmin));

        AppException exception = assertThrows(AppException.class, () ->
                authService.impersonate("admin-2", ADMIN_ID, "127.0.0.1"));

        assertEquals(ErrorCode.IMPERSONATE_TARGET_ADMIN, exception.getErrorCode());
        verify(sessionRepository, never()).save(any(Session.class));
        verify(authAuditPort, never()).record(any(), any(), any(), eq("IMPERSONATE_START"), any(), any());
    }

    @Test
    void impersonate_recordsTheImpersonatorOnTheSession_soRefreshCanKeepIt() {
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(jwtUtil.generateAccessToken(any(), any(), any(), isNull(), eq(ADMIN_ID), any(), any())).thenReturn("imp-access-token");
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("imp-refresh-token");
        when(jwtUtil.hashToken("imp-refresh-token")).thenReturn("imp-refresh-hash");

        authService.impersonate(testUser.getId(), ADMIN_ID, "127.0.0.1");

        ArgumentCaptor<Session> saved = ArgumentCaptor.forClass(Session.class);
        verify(sessionRepository).save(saved.capture());
        assertEquals(testUser.getId(), saved.getValue().getUserId());
        assertEquals(ADMIN_ID, saved.getValue().getImpersonatorId());
    }

    /**
     * Before V26 refresh issued a plain token: the first rotation (every 15 minutes) silently turned the
     * impersonation into the target's own session — no claim, revert refused, the H22 block gone.
     */
    @Test
    void refresh_ofAnImpersonationSession_keepsTheImpersonatorOnTheNewSessionAndToken() {
        Session session = activeSession("imp-session", "hash_A");
        session.setImpersonatorId(ADMIN_ID);

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_A"))
                .thenReturn(Optional.of(session));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("raw_refresh_B");
        when(jwtUtil.hashToken("raw_refresh_B")).thenReturn("hash_B");
        when(jwtUtil.generateAccessToken(eq(testUser.getId()), any(), any(), isNull(), eq(ADMIN_ID), any(), any()))
                .thenReturn("imp_access_B");
        when(jwtUtil.getAccessTokenExpirationMs()).thenReturn(900000L);
        when(jwtUtil.getRefreshTokenExpirationMs()).thenReturn(604800000L);

        AuthResponse response = authService.refresh("raw_refresh_A", ClientType.WEB, "127.0.0.1", "Mozilla");

        assertEquals("imp_access_B", response.getAccessToken());
        assertNotNull(session.getRevokedAt());
        ArgumentCaptor<Session> saved = ArgumentCaptor.forClass(Session.class);
        verify(sessionRepository, times(2)).save(saved.capture());
        Session rotated = saved.getAllValues().get(1);
        assertEquals("hash_B", rotated.getRefreshTokenHash());
        assertEquals(ADMIN_ID, rotated.getImpersonatorId());
        // Never a token WITHOUT the impersonator claim.
        verify(jwtUtil, never()).generateAccessToken(any(), any(), any(), any(), isNull(), any(), any());
    }

    @Test
    void refresh_ofAnImpersonationSession_isRefusedOnceTheImpersonatorIsNoLongerAdmin() {
        Session session = activeSession("imp-session", "hash_A");
        session.setImpersonatorId(ADMIN_ID);
        User demoted = User.builder().id(ADMIN_ID).role(UserRole.USER).sessionVersion(1).build();

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_A"))
                .thenReturn(Optional.of(session));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(demoted));

        AppException exception = assertThrows(AppException.class, () ->
                authService.refresh("raw_refresh_A", ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.INVALID_TOKEN, exception.getErrorCode());
        assertNotNull(session.getRevokedAt());
        verify(jwtUtil, never()).generateRandomRefreshToken();
    }

    // ---------------------------------------------------------------------------------
    // P5 MỤC 5 (2026-09-08) — revertImpersonation nay thu hồi phiên đóng vai
    // ---------------------------------------------------------------------------------

    /**
     * ⚠️ Trước lượt vá này {@code revertImpersonation} không nhận refresh token của phiên đang thoát
     * ra và không thu hồi gì cả — session của NẠN NHÂN (tạo lúc {@code impersonate}) sống đủ 7 ngày
     * sau khi admin đã "thoát vai". Test này ghim đúng hệ quả: session khớp hash phải được revoke,
     * và session của một người KHÁC (đồng tên trùng hash không xảy ra, nhưng đây là mệnh đề "đúng
     * session, không phải bất kỳ session nào của user") không bị đụng vào.
     */
    @Test
    void revertImpersonation_revokesTheImpersonationSessionIdentifiedByItsRefreshToken() {
        Session impersonationSession = activeSession("imp-session-1", "imp-hash");
        impersonationSession.setUserId(testUser.getId());

        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(jwtUtil.hashToken("imp-raw-refresh")).thenReturn("imp-hash");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNull("imp-hash"))
                .thenReturn(Optional.of(impersonationSession));
        when(jwtUtil.generateAccessToken(eq(ADMIN_ID), any(), any(), isNull(), isNull(), any(), any()))
                .thenReturn("admin-access-token");
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("admin-refresh-token");
        when(jwtUtil.hashToken("admin-refresh-token")).thenReturn("admin-refresh-hash");

        AuthResponse response = authService.revertImpersonation(ADMIN_ID, "imp-raw-refresh", "127.0.0.1");

        assertEquals("admin-access-token", response.getAccessToken());
        assertNotNull(impersonationSession.getRevokedAt());
        verify(sessionRepository).save(impersonationSession);
        // Session MỚI của admin cũng phải được lưu — hai save() riêng biệt, không lẫn vào nhau.
        verify(sessionRepository, times(2)).save(any(Session.class));
        verify(authAuditPort).record(null, null, ADMIN_ID, "IMPERSONATE_END", "USER", ADMIN_ID);
    }

    /** Không có cookie refresh token (gọi tay/test thiếu nó) ⇒ không có gì để thu hồi, KHÔNG chặn admin thoát vai. */
    @Test
    void revertImpersonation_withoutARefreshTokenCookie_skipsRevocationButStillIssuesAdminTokens() {
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(jwtUtil.generateAccessToken(eq(ADMIN_ID), any(), any(), isNull(), isNull(), any(), any()))
                .thenReturn("admin-access-token");
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("admin-refresh-token");
        when(jwtUtil.hashToken("admin-refresh-token")).thenReturn("admin-refresh-hash");

        AuthResponse response = authService.revertImpersonation(ADMIN_ID, null, "127.0.0.1");

        assertEquals("admin-access-token", response.getAccessToken());
        verify(sessionRepository, never()).findByRefreshTokenHashAndRevokedAtIsNull(any());
        // Đúng một save() — session MỚI của admin, không có session cũ nào để revoke.
        verify(sessionRepository, times(1)).save(any(Session.class));
    }

    @Test
    void changePassword_isBlockedDuringAnImpersonationSession() {
        // OPEN_ITEMS H22 (P8-7) / sequence P8 msg#17. `changePassword` bump `sessionVersion` và thu
        // hồi mọi refresh token, nên nếu không chặn, một admin đang đóng vai đá được nạn nhân khỏi
        // MỌI thiết bị bằng một hành động họ không thực hiện.
        ChangePasswordRequest request = ChangePasswordRequest.builder()
                .currentPassword("raw_password")
                .newPassword("Str0ng!NewPass")
                .build();

        AppException exception = assertThrows(AppException.class, () ->
                authService.changePassword(testUser.getId(), ADMIN_ID, request,
                        ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.IMPERSONATE_ACTION_BLOCKED, exception.getErrorCode());
        // Guard đứng TRƯỚC rate limit: một thao tác bị cấm không được tiêu quota của nạn nhân.
        verify(rateLimitService, never()).isPasswordChangeAllowed(any());
        verify(userService, never()).save(any(User.class));
        verify(sessionRepository, never()).revokeAllByUserId(any(), any());
    }

    @Test
    void revertImpersonation_ShouldGenerateTokensForAdmin() {
        String adminId = ADMIN_ID;
        User adminUser = adminCaller();
        when(userService.findById(adminId)).thenReturn(Optional.of(adminUser));
        when(jwtUtil.generateAccessToken(eq(adminId), eq("ADMIN"), eq(1), isNull(), isNull(), any(), any()))
                .thenReturn("admin-access-token");
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("admin-refresh-token");
        when(jwtUtil.hashToken("admin-refresh-token")).thenReturn("admin-refresh-hash");

        AuthResponse response = authService.revertImpersonation(adminId, null, "127.0.0.1");

        assertNotNull(response);
        assertEquals("admin-access-token", response.getAccessToken());
        assertEquals("admin-refresh-token", response.getRefreshToken());
        verify(sessionRepository).save(any(Session.class));
        verify(authAuditPort).record(null, null, adminId, "IMPERSONATE_END", "USER", adminId);
    }
    // ---------------------------------------------------------------------------------
    // QA VQ-08 / VQ-09 (2026-10-09) — sign-in family + absolute cap (end-to-end in SessionRevocationIntegrationTest and
    // SessionAbsoluteCapIntegrationTest; these pin the service rules without a database)
    // ---------------------------------------------------------------------------------

    @Test
    void vq09_refreshIsRefusedAtTheAbsoluteCap_withoutRevokingTheSession() {
        // A row from before V77: no sign-in columns, created 30 days ago, refresh window still open.
        Session session = activeSession("session-old", "hash_A");
        session.setCreatedAt(LocalDateTime.now().minusDays(30).minusMinutes(1));
        session.setExpiresAt(LocalDateTime.now().plusDays(1));

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_A")).thenReturn(Optional.of(session));

        AppException exception = assertThrows(AppException.class, () ->
                authService.refresh("raw_refresh_A", ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.INVALID_TOKEN, exception.getErrorCode());
        // Not revoked: a retry of this token must not look like refresh-token theft (which logs out every device).
        assertNull(session.getRevokedAt());
        verify(sessionRepository, never()).save(any());
        verify(jwtUtil, never()).generateRandomRefreshToken();
    }

    @Test
    void vq09_rotationCarriesTheSignInAndClipsTheWindowToItsHardEnd() {
        LocalDateTime loggedIn = LocalDateTime.now().minusDays(28);
        Session session = activeSession("session-A", "hash_A");
        session.setFamilyId("family-1");
        session.setAuthenticatedAt(loggedIn);
        session.setAbsoluteExpiresAt(loggedIn.plusDays(30));

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_A")).thenReturn(Optional.of(session));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("raw_refresh_B");
        when(jwtUtil.hashToken("raw_refresh_B")).thenReturn("hash_B");
        when(jwtUtil.generateAccessToken(any(), any(), any(), any(), any(), eq("family-1"), any())).thenReturn("access_B");
        when(jwtUtil.getAccessTokenExpirationMs()).thenReturn(900000L);
        when(jwtUtil.getRefreshTokenExpirationMs()).thenReturn(604800000L);

        AuthResponse response = authService.refresh("raw_refresh_A", ClientType.WEB, "127.0.0.1", "Mozilla");

        assertEquals("access_B", response.getAccessToken());
        ArgumentCaptor<Session> saved = ArgumentCaptor.forClass(Session.class);
        verify(sessionRepository, times(2)).save(saved.capture());
        Session rotated = saved.getAllValues().get(1);
        assertEquals("family-1", rotated.getFamilyId());
        assertEquals(loggedIn, rotated.getAuthenticatedAt());
        assertEquals(loggedIn.plusDays(30), rotated.getAbsoluteExpiresAt());
        assertEquals(loggedIn.plusDays(30), rotated.getExpiresAt(), "the 7-day window is clipped to the sign-in's hard end");
    }

    @Test
    void vq09_theAbsoluteCapMustBeAtLeastOneDay() {
        assertThrows(IllegalStateException.class, () -> authService.setAbsoluteSessionDays(0));
    }

    @Test
    void vq08_logoutWithTheRefreshTokenEndsTheWholeSignIn() {
        Session callerSession = activeSession("session-A", "hash_A");
        callerSession.setFamilyId("family-1");

        when(jwtUtil.hashToken("raw_refresh_A")).thenReturn("hash_A");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNull("hash_A")).thenReturn(Optional.of(callerSession));

        authService.logout("raw_refresh_A", testUser.getId(), "family-1");

        // r3-final: twice on purpose — the second statement's fresh snapshot catches a row a concurrent refresh rotated in.
        verify(sessionRepository, times(2)).revokeFamily(eq("family-1"), any());
        // Same family as the access token's sid: nothing else to end.
        verify(sessionRepository, never()).revokeFamilyOfUser(any(), any(), any());
    }

    @Test
    void vq08_logoutWithoutARefreshCookieStillEndsTheAccessTokensOwnSignIn() {
        when(sessionRepository.revokeFamilyOfUser(eq("family-9"), eq(testUser.getId()), any())).thenReturn(1, 0);

        authService.logout(null, testUser.getId(), "family-9");

        verify(sessionRepository, times(2)).revokeFamilyOfUser(eq("family-9"), eq(testUser.getId()), any());
        verify(sessionRepository, never()).revokeAllByUserId(any(), any());
    }

    // ---- r3-final (review of VQ-08/VQ-09) ----------------------------------------------------------------------------

    /** The first UPDATE skipped the row a racing refresh held; only the second one (new snapshot) ends the rotated row. */
    @Test
    void r3_logoutByAccessTokenStillEndsTheSignInWhenOnlyTheSecondStatementFindsTheRotatedRow() {
        when(sessionRepository.revokeFamilyOfUser(eq("family-9"), eq(testUser.getId()), any())).thenReturn(0, 1);

        authService.logout(null, testUser.getId(), "family-9");

        verify(sessionRepository, times(2)).revokeFamilyOfUser(eq("family-9"), eq(testUser.getId()), any());
    }

    @Test
    void r3_logoutAllDevicesAlsoEndsTheImpersonationsTheCallerStarted() {
        User admin = adminCaller();
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(admin));

        authService.logoutAllDevices(ADMIN_ID, null);

        assertEquals(2, admin.getSessionVersion());
        verify(sessionRepository, times(2)).revokeAllByUserId(eq(ADMIN_ID), any());
        verify(sessionRepository, times(2)).revokeImpersonationsStartedBy(eq(ADMIN_ID), any());
    }

    @Test
    void r3_logoutAllDevicesIsBlockedDuringAnImpersonationSession() {
        AppException exception = assertThrows(AppException.class, () ->
                authService.logoutAllDevices(testUser.getId(), ADMIN_ID));

        assertEquals(ErrorCode.IMPERSONATE_ACTION_BLOCKED, exception.getErrorCode());
        verifyNoInteractions(sessionRepository);
        verify(userService, never()).save(any());
    }

    @Test
    void r3_impersonateEndsTheAdminsOwnSignInWhoseCookiesItReplaces() {
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("imp-refresh-token");
        when(jwtUtil.hashToken("imp-refresh-token")).thenReturn("imp-refresh-hash");

        authService.impersonate(testUser.getId(), ADMIN_ID, "127.0.0.1", "admin-family");

        verify(sessionRepository).revokeFamilyOfUser(eq("admin-family"), eq(ADMIN_ID), any());
    }

    @Test
    void r3_impersonateWithoutTheAdminsSidEndsNothingElse() {
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));
        when(userService.findById(testUser.getId())).thenReturn(Optional.of(testUser));
        when(jwtUtil.generateRandomRefreshToken()).thenReturn("imp-refresh-token");
        when(jwtUtil.hashToken("imp-refresh-token")).thenReturn("imp-refresh-hash");

        authService.impersonate(testUser.getId(), ADMIN_ID, "127.0.0.1");

        verify(sessionRepository, never()).revokeFamilyOfUser(any(), any(), any());
    }

    @Test
    void r3_refreshReuseAlsoEndsTheImpersonationsTheUserStarted() {
        Session rotatedAway = activeSession("session-old", "hash_old");
        rotatedAway.setUserId(ADMIN_ID);
        rotatedAway.setRevokedAt(LocalDateTime.now().minusMinutes(1));
        when(jwtUtil.hashToken("raw_old")).thenReturn("hash_old");
        when(sessionRepository.findByRefreshTokenHashAndRevokedAtIsNullForUpdate("hash_old")).thenReturn(Optional.empty());
        when(sessionRepository.findByRefreshTokenHash("hash_old")).thenReturn(Optional.of(rotatedAway));
        when(userService.findById(ADMIN_ID)).thenReturn(Optional.of(adminCaller()));

        assertThrows(AppException.class, () -> authService.refresh("raw_old", ClientType.WEB, "127.0.0.1", "ua"));

        verify(sessionRepository, times(2)).revokeAllByUserId(eq(ADMIN_ID), any());
        verify(sessionRepository, times(2)).revokeImpersonationsStartedBy(eq(ADMIN_ID), any());
    }
}
