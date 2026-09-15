package xyz.hustlytasker.auth.service;

import xyz.hustlytasker.auth.dto.response.AdminUserResponse;
import xyz.hustlytasker.common.dto.response.PageResponse;
import xyz.hustlytasker.user.entity.UserRole;

/**
 * AF Giai đoạn E (OPEN_ITEMS N48 (2), Q-AF-1 = (a)) — quản trị user của ADMIN HỆ THỐNG ({@code UserRole.ADMIN}).
 *
 * <p>Mọi method gọi {@code SystemAdminGuard} TRƯỚC mọi lượt đọc đích: người không có quyền nhận 403 chung cho id có thật lẫn id
 * bịa. Hệ cũ không có luồng nào đang chạy (AF-1) — chỉ mượn tên action audit của {@code user-actions.ts}.
 */
public interface UserAdminService {

    /**
     * Tìm theo {@code email} / {@code username} / {@code displayName}, không phân biệt hoa thường; {@code %} {@code _} là chữ.
     * {@code q} trim, quá 100 ký tự ⇒ 400. {@code page} tính từ 1, {@code size} kẹp 1..100. Mới tạo trước.
     */
    PageResponse<AdminUserResponse> search(String adminUserId, String q, UserRole role, int page, int size);

    /**
     * Khoá (D-AF-19): một UPDATE có điều kiện ghi {@code roleBeforeLock}, đổi role sang LOCKED, bump {@code sessionVersion}; rồi thu
     * hồi mọi refresh session. Đích ADMIN (kể cả chính mình) ⇒ 1345; đã LOCKED ⇒ no-op; không có ⇒ 1001.
     */
    AdminUserResponse lock(String adminUserId, String targetUserId);

    /**
     * Mở khoá (D-AF-17): role = {@code requestedRole} (chỉ USER/CLIENT, khác ⇒ 400) nếu có, không thì {@code roleBeforeLock}, không
     * có cả hai ⇒ 1346. Tài khoản chưa khoá ⇒ no-op. Không bump {@code sessionVersion}.
     */
    AdminUserResponse unlock(String adminUserId, String targetUserId, UserRole requestedRole);

    /**
     * Gửi OTP đặt lại mật khẩu tới email của chính chủ — cùng lõi với quên mật khẩu, cùng trần theo email. Đích LOCKED hoặc không
     * có email ⇒ 1347. Không đụng phiên đang sống.
     */
    void triggerPasswordReset(String adminUserId, String targetUserId, String ipAddress);
}
