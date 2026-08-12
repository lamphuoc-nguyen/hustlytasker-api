package xyz.hustlytasker.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import xyz.hustlytasker.auth.dto.request.LoginRequest;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.entity.ClientType;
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

    @InjectMocks
    private AuthServiceImpl authService;

    private User testUser;

    @BeforeEach
    void setUp() {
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
        when(jwtUtil.generateAccessToken(any(), any(), any())).thenReturn("access_jwt_token");
        when(jwtUtil.getAccessTokenExpirationMs()).thenReturn(900000L);
        when(jwtUtil.getRefreshTokenExpirationMs()).thenReturn(604800000L);

        AuthResponse response = authService.login(request, ClientType.WEB, "127.0.0.1", "Mozilla");

        assertNotNull(response);
        assertEquals("access_jwt_token", response.getAccessToken());
        assertEquals("raw_refresh_token", response.getRefreshToken());
        verify(userService, times(1)).save(testUser);
        verify(sessionRepository, times(1)).save(any());
    }

    @Test
    void shouldLockAccountAfter5FailedAttempts() {
        LoginRequest request = new LoginRequest("test@example.com", "WrongPass!");
        testUser.setFailedLoginAttempts(4);

        when(rateLimitService.isLoginIpAllowed(any())).thenReturn(true);
        when(userService.findByEmail("test@example.com")).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches("WrongPass!", "encoded_password")).thenReturn(false);

        AppException exception = assertThrows(AppException.class, () ->
                authService.login(request, ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.INVALID_CREDENTIALS, exception.getErrorCode());
        assertEquals(5, testUser.getFailedLoginAttempts());
        assertNotNull(testUser.getLockedUntil());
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
}
