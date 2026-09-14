package xyz.hustlytasker.auth.dto.response;

import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;

import java.time.LocalDateTime;

/**
 * AF E2 — một dòng user trong màn quản trị hệ thống.
 *
 * <p>Danh sách trường là DANH SÁCH TRẮNG, không phải "entity trừ vài cột": {@code password}, {@code payment*},
 * {@code phoneNumber}, {@code googleId}, {@code lastLoginIp}, {@code sessionVersion} không bao giờ ra khỏi server qua đường này.
 * Thêm cột mới vào {@code User} không tự lộ ra đây. Không dùng {@code UserResponse} — lớp đó là của CHÍNH người gọi và mang
 * thông tin ngân hàng (xem javadoc của nó).
 */
public record AdminUserResponse(
        String id,
        String username,
        String email,
        String displayName,
        String avatarUrl,
        UserRole role,
        UserRole roleBeforeLock,
        Boolean emailVerified,
        String authProvider,
        LocalDateTime lockedUntil,
        LocalDateTime lastLoginAt,
        LocalDateTime createdAt
) {
    public static AdminUserResponse from(User u) {
        return new AdminUserResponse(u.getId(), u.getUsername(), u.getEmail(), u.getDisplayName(), u.getAvatarUrl(),
                u.getRole(), u.getRoleBeforeLock(), u.getEmailVerified(), u.getAuthProvider(), u.getLockedUntil(),
                u.getLastLoginAt(), u.getCreatedAt());
    }
}
