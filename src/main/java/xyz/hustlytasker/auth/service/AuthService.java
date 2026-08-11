package xyz.hustlytasker.auth.service;

import xyz.hustlytasker.auth.dto.request.*;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.dto.response.VerifyOtpResponse;
import xyz.hustlytasker.auth.entity.ClientType;

public interface AuthService {

    AuthResponse login(LoginRequest request, ClientType clientType, String ipAddress, String userAgent);

    AuthResponse loginWithOAuth2(String userId, ClientType clientType, String ipAddress, String userAgent);

    AuthResponse refresh(String refreshToken, ClientType clientType, String ipAddress, String userAgent);

    void logout(String refreshToken, String userId);

    void logoutAllDevices(String userId);

    void signup(SignupRequest request, String ipAddress, String baseUrl);

    void verifyEmail(String token);

    void forgotPassword(ForgotPasswordRequest request, String ipAddress);

    VerifyOtpResponse verifyOtp(VerifyOtpRequest request);

    void resetPassword(ResetPasswordRequest request);
}