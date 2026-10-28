package xyz.hustlytasker.user.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.entity.User;

/**
 * Thông tin ĐẦY ĐỦ của chính người đang đăng nhập — chỉ phục vụ {@code GET /api/v1/users/me}.
 *
 * <p>⚠️ <b>Đừng dùng lớp này cho bất kỳ endpoint nào trả về NGƯỜI KHÁC.</b> Nó chứa email và, từ
 * P8 Giai đoạn B, cả thông tin ngân hàng. Endpoint công khai
 * {@code GET /api/v1/users/{username}} có lớp riêng {@link UserPublicResponse} và <b>phải giữ
 * nguyên như vậy</b> — cảnh báo này chính là mục B1 của checklist P8. {@code UserPublicResponse}
 * đã được đối chiếu lại 2026-09-05: nó trả {@code id}/{@code username}/{@code displayName}/
 * {@code avatarUrl}, không đụng cột nhạy cảm nào.
 *
 * <h2>Năm trường thêm ở P8 Giai đoạn B (quyết định D4)</h2>
 * {@code nickname}, {@code phoneNumber}, {@code paymentBankName}, {@code paymentAccountNum},
 * {@code paymentQrUrl} — trước lượt này <b>không đường Java nào trả về chúng</b>, nên form hồ sơ
 * của P8 không có gì để hiển thị (§2.2 của checklist). Thêm trường vào response ĐỌC không đổi
 * hành vi của ai: dữ liệu vốn là của chính người gọi, và họ đã thấy nó trên màn hình hệ cũ.
 *
 * <p>⚠️ Ba trường {@code payment*} chỉ ĐỌC ở đây. Đường GHI của chúng nằm ở
 * {@code uploadPaymentQr} (Giai đoạn F), không phải {@code PATCH /users/me} — xem javadoc
 * {@code UpdateMyProfileRequest} cho lý do đầy đủ ({@code P8-9}).
 */
@Data
@Builder
public class UserResponse {
    private String id;
    private String username;
    private String email;
    private UserRole role;
    private String avatarUrl;
    private String displayName;
    private Boolean emailVerified;

    // --- P8 Giai đoạn B (D4) — năm cột hệ cũ hiển thị mà API này chưa từng trả về ---
    private String nickname;
    private String phoneNumber;
    /** V103 (deadline time zones) — the person's IANA zone; null = not set (deadlines are then shown in Asia/Ho_Chi_Minh). */
    private String timeZone;
    private String paymentBankName;
    private String paymentAccountNum;
    private String paymentQrUrl;

    // Set only by GET /me during an impersonation session: the system admin really behind it, so the UI
    // can show who is "viewing as" this user and offer the way back. fromEntity() never fills it.
    private ImpersonatorInfo impersonator;

    @Data
    @Builder
    public static class ImpersonatorInfo {
        private String id;
        private String username;
        private String displayName;
    }

    public static UserResponse fromEntity(User user) {
        return UserResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .role(user.getRole())
                .avatarUrl(user.getAvatarUrl())
                .displayName(user.getDisplayName())
                .emailVerified(user.getEmailVerified())
                .nickname(user.getNickname())
                .phoneNumber(user.getPhoneNumber())
                .timeZone(user.getTimeZone())
                .paymentBankName(user.getPaymentBankName())
                .paymentAccountNum(user.getPaymentAccountNum())
                .paymentQrUrl(user.getPaymentQrUrl())
                .build();
    }
}
