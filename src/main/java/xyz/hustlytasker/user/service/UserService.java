package xyz.hustlytasker.user.service;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import xyz.hustlytasker.user.dto.request.UpdateMyProfileRequest;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;

import java.time.LocalDateTime;
import java.util.Optional;

public interface UserService {

    /**
     * Tra hồ sơ công khai theo username. OC B2 (OPEN_ITEMS N47-6, Q-OC-2 = c): trần 30/phút theo người gọi (429), và chỉ
     * trả người CHUNG ít nhất một profile đang hoạt động với người gọi (hoặc chính người gọi); còn lại {@code USER_NOT_FOUND}
     * giống hệt username không tồn tại, để endpoint không thành máy dò tài khoản xuyên tenant.
     */
    User getUserByUsername(String callerUserId, String username);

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
    User updateMyProfile(String callerUserId, String impersonatorId, UpdateMyProfileRequest request);

    /**
     * P8 F1 — đổi ảnh đại diện của CHÍNH mình. Guard là D3 y hệt {@link #updateMyProfile}: không có
     * tham số định danh nào, {@code callerUserId} đến từ {@code SecurityContext}. Hệ cũ từng nhận
     * {@code userId} từ client ở đúng hàm này và phải vá ("AUDIT R1 — BLOCKER",
     * {@code upload-actions.ts:122-125}).
     */
    User updateAvatar(String callerUserId, String impersonatorId, org.springframework.web.multipart.MultipartFile file);

    /**
     * P8 F1 + {@code P8-9} — ảnh QR nhận tiền, GHI CÙNG LƯỢT với tên ngân hàng và số tài khoản.
     *
     * <p>⚠️ Ba cột này đi chung một lượt ghi là <b>có chủ đích</b>, không phải tiện tay: hệ cũ chỉ có
     * đúng một writer cho cả ba ({@code upload-actions.ts:100-108}) và người dùng nhập chúng trong
     * cùng một form. Tách ra thành hai đường ghi sẽ tạo ra một trạng thái hệ cũ chưa từng có — ảnh QR
     * của tài khoản này, số hiển thị của tài khoản kia — trên đúng màn hình để người khác chuyển
     * tiền vào. Đó là lý do Giai đoạn B đã LOẠI hai cột này khỏi {@code PATCH /users/me}.
     *
     * <p><b>OC B1 (OPEN_ITEMS N47-5, Q-OC-1 chốt 2026-09-17) — áp cho cả ba đường ghi hồ sơ cá nhân.</b>
     * {@code impersonatorId} khác {@code null} (claim của phiên đóng vai) ⇒ {@code IMPERSONATE_ACTION_BLOCKED} (1252)
     * trước mọi lượt đọc/ghi/xử lý ảnh: admin đóng vai không được đổi hồ sơ, ảnh đại diện, và nhất là tài khoản nhận
     * lương của nạn nhân. Bố cục dashboard KHÔNG thuộc nhóm này (FE lưu tự động, không phải dữ liệu nhận dạng).
     */
    User updatePaymentQr(String callerUserId, String impersonatorId, org.springframework.web.multipart.MultipartFile file,
                         String bankName, String accountNum);

    Optional<User> findById(String id);

    /** QA VQ-35 — ignores case and surrounding spaces; deterministic (oldest account) if a database still holds duplicates. */
    Optional<User> findByEmail(String email);
    Optional<User> findByUsername(String username);
    Optional<User> findByGoogleId(String googleId);
    User save(User user);

    /**
     * QA VQ-35 — inserts a NEW account (signup, Google sign-in): the e-mail is stored normalised, and an address already used by
     * another account in any case, or a taken username / Google id, is refused with {@code USER_ALREADY_EXISTS} (1002) —
     * including the race two concurrent writers lose at the database (V78 unique index), which is flushed here so it surfaces as
     * that business error instead of a constraint violation at commit.
     */
    User createUser(User user);

    // ---- AF Giai đoạn E — chỉ {@code SystemAdminGuard}-gated callers ({@code auth.UserAdminServiceImpl}) ------------------
    // Module `auth` không được phụ thuộc `user::repository` (auth/package-info.java), nên các lệnh dưới lộ qua service.

    /** {@code likePattern} đã escape + bọc {@code %}; {@code role} NULL ⇒ mọi role. */
    Page<User> searchForAdmin(String likePattern, UserRole role, Pageable pageable);

    /** Xem {@code UserRepository.lockIfLockable}. @return số hàng đổi (0 hoặc 1). */
    int lockIfLockable(String userId, LocalDateTime now);

    /** Xem {@code UserRepository.unlockIfLocked}. @return số hàng đổi (0 hoặc 1). */
    int unlockIfLocked(String userId, UserRole role, LocalDateTime now);

}
