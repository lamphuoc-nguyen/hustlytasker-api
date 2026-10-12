package xyz.hustlytasker.auth.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.auth.dto.response.AdminUserResponse;
import xyz.hustlytasker.auth.repository.SessionRepository;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.auth.service.UserAdminService;
import xyz.hustlytasker.common.dto.response.PageResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.service.SystemAdminGuard;
import xyz.hustlytasker.user.service.UserService;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserAdminServiceImpl implements UserAdminService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    private static final int MAX_QUERY_LENGTH = 100;
    private static final int MAX_PAGE_SIZE = 100;
    /**
     * D-AF-17: mở khoá không phải đường nâng quyền — ADMIN/AGENCY_ADMIN không nhận qua body. OC B6 (Q-OC-6 = b): bỏ CLIENT — role đó
     * nay bị {@code User.isLockedAt} khoá ở mọi cửa, "mở khoá về CLIENT" là trả về một tài khoản vẫn không đăng nhập được.
     */
    private static final Set<UserRole> UNLOCK_ROLES = EnumSet.of(UserRole.USER);

    private final SystemAdminGuard systemAdminGuard;
    private final UserService userService;
    private final SessionRepository sessionRepository;
    private final AuthService authService;
    private final RateLimitService rateLimitService;
    private final AuditPort authAuditPort;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<AdminUserResponse> search(String adminUserId, String q, UserRole role, int page, int size) {
        systemAdminGuard.requireSystemAdmin(adminUserId);
        String trimmed = q == null ? "" : q.trim();
        if (trimmed.length() > MAX_QUERY_LENGTH) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        String pattern = "%" + escapeLike(trimmed.toLowerCase()) + "%";
        PageRequest pageable = PageRequest.of(Math.max(page, 1) - 1, Math.min(Math.max(size, 1), MAX_PAGE_SIZE),
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
        return PageResponse.of(userService.searchForAdmin(pattern, role, pageable).map(AdminUserResponse::from));
    }

    /**
     * D-AF-19. Vì sao một lệnh UPDATE có điều kiện chứ không đọc-rồi-ghi: hai admin khoá cùng lúc sẽ cùng đọc thấy role USER, và
     * lượt thứ hai ghi đè {@code roleBeforeLock} bằng LOCKED của lượt đầu ⇒ role gốc mất vĩnh viễn. Điều kiện
     * {@code role NOT IN ('LOCKED','ADMIN')} làm lượt thứ hai đếm 0 ⇒ no-op. Đọc lại SAU lệnh chỉ để phân loại lý do đếm 0.
     */
    @Override
    @Transactional
    public AdminUserResponse lock(String adminUserId, String targetUserId) {
        systemAdminGuard.requireSystemAdmin(adminUserId);
        LocalDateTime now = LocalDateTime.now();
        int updated = userService.lockIfLockable(targetUserId, now);
        User user = userService.findById(targetUserId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (updated == 0) {
            if (user.getRole() == UserRole.ADMIN) {
                throw new AppException(ErrorCode.USER_ADMIN_TARGET_PROTECTED);
            }
            return AdminUserResponse.from(user);
        }
        // sessionVersion đã bump trong cùng lệnh (giết mọi access token); refresh token thì phải thu hồi riêng — cùng lý do
        // changePassword ghi ở javadoc của nó.
        sessionRepository.revokeAllByUserId(targetUserId, now);
        // r3-final: and any impersonation the locked account started (a former admin's rows carry the victim's userId).
        sessionRepository.revokeImpersonationsStartedBy(targetUserId, now);
        AUDIT_LOG.warn("event=USER_LOCKED_BY_ADMIN adminUserId={} targetUserId={} previousRole={}",
                adminUserId, targetUserId, user.getRoleBeforeLock());
        recordAudit(adminUserId, "user.deactivated", targetUserId);
        return AdminUserResponse.from(user);
    }

    @Override
    @Transactional
    public AdminUserResponse unlock(String adminUserId, String targetUserId, UserRole requestedRole) {
        systemAdminGuard.requireSystemAdmin(adminUserId);
        if (requestedRole != null && !UNLOCK_ROLES.contains(requestedRole)) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        User user = userService.findById(targetUserId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (user.getRole() != UserRole.LOCKED) {
            return AdminUserResponse.from(user);
        }
        UserRole restored = requestedRole != null ? requestedRole : user.getRoleBeforeLock();
        // OC B6: roleBeforeLock = CLIENT (khoá trước bản vá) không được tự khôi phục — cùng mã với "không có role cũ", admin chọn USER.
        if (restored == null || restored == UserRole.CLIENT) {
            throw new AppException(ErrorCode.USER_UNLOCK_ROLE_REQUIRED);
        }
        int updated = userService.unlockIfLocked(targetUserId, restored, LocalDateTime.now());
        User after = userService.findById(targetUserId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (updated == 0) {
            // Một lượt mở khoá khác vừa commit chen giữa — trạng thái cuối đã là "không khoá", không ghi audit lần hai.
            return AdminUserResponse.from(after);
        }
        AUDIT_LOG.info("event=USER_UNLOCKED_BY_ADMIN adminUserId={} targetUserId={} restoredRole={}",
                adminUserId, targetUserId, restored);
        recordAudit(adminUserId, "user.reactivated", targetUserId);
        return AdminUserResponse.from(after);
    }

    @Override
    @Transactional
    public void triggerPasswordReset(String adminUserId, String targetUserId, String ipAddress) {
        systemAdminGuard.requireSystemAdmin(adminUserId);
        User user = userService.findById(targetUserId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        String email = user.getEmail() == null ? "" : user.getEmail().toLowerCase().trim();
        // Hệ cũ: "User đã bị deactivated. Reactivate trước khi reset password" (user-actions.ts:515). OTP cho tài khoản không
        // đăng nhập được chỉ là thư rác tới chính chủ.
        if (user.getRole() == UserRole.LOCKED || email.isEmpty()) {
            throw new AppException(ErrorCode.USER_PASSWORD_RESET_UNAVAILABLE);
        }
        // Dùng CHUNG trần theo email của luồng quên mật khẩu công khai — admin không bơm thư quá trần đó.
        if (!rateLimitService.isOtpRequestAllowedByEmail(email)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        authService.issuePasswordResetOtp(user, email, ipAddress);
        AUDIT_LOG.info("event=ADMIN_FORCE_RESET_TRIGGERED adminUserId={} targetUserId={} ip={}",
                adminUserId, targetUserId, ipAddress);
        recordAudit(adminUserId, "auth.admin_force_reset_triggered", targetUserId);
    }

    /**
     * Bọc try/catch — luật P7 F1 vế (a), cùng khuôn {@code recordPasswordChangedAudit}: hàng {@code User} (role,
     * {@code roleBeforeLock}) hoặc hàng {@code PasswordResetOTP} chính là vết; dòng {@code AUTH_AUDIT} ngay trên là bản dự phòng.
     * Hai trục tenant {@code null}: hành động cấp hệ thống.
     */
    private void recordAudit(String adminUserId, String action, String targetUserId) {
        try {
            authAuditPort.record(null, null, adminUserId, action, "User", targetUserId);
        } catch (RuntimeException e) {
            log.warn("{} audit_write_failed adminUserId={} targetUserId={}", action, adminUserId, targetUserId, e);
        }
    }

    /** {@code \} trước, rồi {@code %} {@code _} — khớp {@code ESCAPE '\'} của câu query. */
    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
