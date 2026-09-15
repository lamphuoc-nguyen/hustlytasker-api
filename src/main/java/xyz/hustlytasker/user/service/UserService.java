package xyz.hustlytasker.user.service;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import xyz.hustlytasker.user.dto.request.UpdateMyProfileRequest;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;

import java.time.LocalDateTime;
import java.util.Optional;

public interface UserService {

    // Khai báo hàm tìm user theo username
    User getUserByUsername(String username);

    /**
     * P8 Giai đoạn B — cập nhật hồ sơ cá nhân của CHÍNH người gọi.
     *
     * <p>⚠️ {@code callerUserId} đến từ {@code SecurityContext}, KHÔNG từ thân request — quyết định
     * D3 / msg#4 (<i>"bỏ qua userId từ client - chống IDOR"</i>). {@link UpdateMyProfileRequest}
     * cố tình không có trường nào định danh người dùng, nên không có đường nào để chạm hàng khác;
     * xem javadoc của DTO đó.
     *
     * @return entity {@code User} sau khi ghi, để controller dựng {@code UserResponse} từ dữ liệu
     *         vừa lưu chứ không từ bản detached mà filter đã load trước đó.
     */
    User updateMyProfile(String callerUserId, UpdateMyProfileRequest request);

    /**
     * P8 F1 — đổi ảnh đại diện của CHÍNH mình. Guard là D3 y hệt {@link #updateMyProfile}: không có
     * tham số định danh nào, {@code callerUserId} đến từ {@code SecurityContext}. Hệ cũ từng nhận
     * {@code userId} từ client ở đúng hàm này và phải vá ("AUDIT R1 — BLOCKER",
     * {@code upload-actions.ts:122-125}).
     */
    User updateAvatar(String callerUserId, org.springframework.web.multipart.MultipartFile file);

    /**
     * P8 F1 + {@code P8-9} — ảnh QR nhận tiền, GHI CÙNG LƯỢT với tên ngân hàng và số tài khoản.
     *
     * <p>⚠️ Ba cột này đi chung một lượt ghi là <b>có chủ đích</b>, không phải tiện tay: hệ cũ chỉ có
     * đúng một writer cho cả ba ({@code upload-actions.ts:100-108}) và người dùng nhập chúng trong
     * cùng một form. Tách ra thành hai đường ghi sẽ tạo ra một trạng thái hệ cũ chưa từng có — ảnh QR
     * của tài khoản này, số hiển thị của tài khoản kia — trên đúng màn hình để người khác chuyển
     * tiền vào. Đó là lý do Giai đoạn B đã LOẠI hai cột này khỏi {@code PATCH /users/me}.
     */
    User updatePaymentQr(String callerUserId, org.springframework.web.multipart.MultipartFile file,
                         String bankName, String accountNum);

    Optional<User> findById(String id);
    Optional<User> findByEmail(String email);
    Optional<User> findByUsername(String username);
    Optional<User> findByGoogleId(String googleId);
    User save(User user);

    // ---- AF Giai đoạn E — chỉ {@code SystemAdminGuard}-gated callers ({@code auth.UserAdminServiceImpl}) ------------------
    // Module `auth` không được phụ thuộc `user::repository` (auth/package-info.java), nên các lệnh dưới lộ qua service.

    /** {@code likePattern} đã escape + bọc {@code %}; {@code role} NULL ⇒ mọi role. */
    Page<User> searchForAdmin(String likePattern, UserRole role, Pageable pageable);

    /** Xem {@code UserRepository.lockIfLockable}. @return số hàng đổi (0 hoặc 1). */
    int lockIfLockable(String userId, LocalDateTime now);

    /** Xem {@code UserRepository.unlockIfLocked}. @return số hàng đổi (0 hoặc 1). */
    int unlockIfLocked(String userId, UserRole role, LocalDateTime now);

}
