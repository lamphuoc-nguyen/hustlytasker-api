package xyz.hustlytasker.user.service;

import xyz.hustlytasker.user.dto.request.SaveDashboardLayoutRequest;
import xyz.hustlytasker.user.dto.response.DashboardLayoutResponse;

/**
 * Bố cục panel widget trang Dashboard, theo tài khoản. {@code callerUserId} luôn đến từ {@code SecurityContext} — cùng
 * guard D3 của {@link UserService#updateMyProfile}.
 *
 * <p>Không ghi {@code AuditLog}: kéo một widget là thao tác giao diện, không phải thay đổi nghiệp vụ — một dòng audit
 * cho mỗi lần kéo sẽ nhấn chìm những dòng có ý nghĩa (cùng lằn ranh F12 đã vạch cho đọc/đánh dấu thông báo).
 */
public interface DashboardLayoutService {

    DashboardLayoutResponse getMyLayout(String callerUserId);

    DashboardLayoutResponse saveMyLayout(String callerUserId, SaveDashboardLayoutRequest request);
}
