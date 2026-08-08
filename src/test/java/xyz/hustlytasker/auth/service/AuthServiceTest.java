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
    void shouldBlockLoginIfUserIsLocked() {
        LoginRequest request = new LoginRequest("test@example.com", "Password123!");
        testUser.setLockedUntil(LocalDateTime.now().plusMinutes(10));

        when(rateLimitService.isLoginIpAllowed(any())).thenReturn(true);
        when(userService.findByEmail("test@example.com")).thenReturn(Optional.of(testUser));

        AppException exception = assertThrows(AppException.class, () ->
                authService.login(request, ClientType.WEB, "127.0.0.1", "Mozilla"));

        assertEquals(ErrorCode.ACCOUNT_LOCKED, exception.getErrorCode());
        verify(passwordEncoder, never()).matches(any(), any());
    }
}
