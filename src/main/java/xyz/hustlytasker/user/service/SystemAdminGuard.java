package xyz.hustlytasker.user.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

/**
 * AF E1 (OPEN_ITEMS N48 (2)) — guard ADMIN HỆ THỐNG dùng chung, nhấc từ {@code BillingAdminServiceImpl.requireSystemAdmin}.
 *
 * <p>Đọc role từ DB mỗi lượt, không tin role trong JWT: một admin vừa bị hạ quyền không giữ quyền quản trị tới khi access token
 * hết hạn. Guard đặt ở service (khuôn {@code impersonate}), không phải {@code @PreAuthorize} — toàn repo không có cái nào, và
 * guard ở controller thì caller nội bộ đi vòng qua được.
 *
 * <p><b>Không có nhánh "đang đóng vai"</b> (D-AF-18): {@code impersonate} từ chối đích ADMIN, nên một principal ADMIN không bao
 * giờ mang claim {@code impersonatorId}. Thêm nhánh đó ở đây là guard không bao giờ đỏ (hình dạng P7-15).
 *
 * <p>Caller gọi guard <b>trước</b> mọi lượt đọc đích — người không có quyền nhận cùng 403 cho id có thật lẫn id bịa.
 */
@Component
@RequiredArgsConstructor
public class SystemAdminGuard {

    private final UserRepository userRepository;

    /** Không có user ⇒ 1001; không phải {@code UserRole.ADMIN} ⇒ {@code FORBIDDEN} 403 chung. */
    public void requireSystemAdmin(String userId) {
        User u = userRepository.findById(userId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (u.getRole() != UserRole.ADMIN) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
    }
}
