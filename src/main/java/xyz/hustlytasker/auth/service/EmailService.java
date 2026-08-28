package xyz.hustlytasker.auth.service;

public interface EmailService {
    void sendOtpEmail(String toEmail, String otpCode);
    void sendVerificationEmail(String toEmail, String verificationUrl);
    void sendPasswordChangedNotification(String toEmail);

    // F03 B2 bước 11: lời mời tham gia workspace. `message` là lời nhắn tuỳ chọn của người mời.
    void sendWorkspaceInvitationEmail(String toEmail, String workspaceName, String inviterUsername, String message);

    // F03 C1/C2 bước 8: báo cho người mời biết lời mời đã được chấp nhận/từ chối.
    void sendWorkspaceInvitationRespondedEmail(String toEmail, String workspaceName, String targetUsername, boolean accepted);

    // F04 B1 bước 6: báo cho editor biết được giao task mới.
    void sendTaskAssignedEmail(String toEmail, String taskTitle, String workspaceName);

    // F04 E1: báo cho editor biết task đã hoàn tất kèm theo tiền công.
    void sendTaskCompletedEmail(String toEmail, String taskTitle, String workspaceName, java.math.BigDecimal wageVND);

    /**
     * F08 D2 — mã PIN double-opt-in cho khách trên link /r/. Gửi SAU khi một quyết định của khách tạo
     * ra một đăng ký đang chờ; chỉ khi khách nhập lại mã này thì {@code GuestSubscription.verifiedAt}
     * mới được đóng dấu và họ mới bắt đầu nhận thư (A11/A12).
     *
     * @param shareName tên link chia sẻ, để khách biết mã này thuộc về việc gì
     */
    void sendGuestSubscriptionPin(String toEmail, String pin, String shareName);

    /**
     * F08 D4 — báo cho khách ĐÃ XÁC MINH rằng có bản mới để xem. Đây là email duy nhất của hệ thống
     * gửi tới một người KHÔNG có tài khoản, nên nó là email duy nhất bắt buộc phải mang link huỷ
     * đăng ký.
     */
    void sendGuestAssetReadyEmail(String toEmail, String assetName, String reviewUrl, String unsubscribeUrl);

    /** F09 D3 — mã xác minh email đăng ký nhận thông báo trên client portal. Cùng khuôn PIN với
     * {@link #sendGuestSubscriptionPin}, nhưng KHÔNG log mã (cùng lý do D8 của F08). */
    void sendPortalNotifyPin(String toEmail, String pin, String clientDisplayName);
}
