package xyz.hustlytasker.auth.service;

public interface EmailService {
    void sendOtpEmail(String toEmail, String otpCode);
    void sendVerificationEmail(String toEmail, String verificationUrl);
    void sendPasswordChangedNotification(String toEmail);

    // F03 B2 bước 11: lời mời tham gia workspace. `message` là lời nhắn tuỳ chọn của người mời.
    void sendWorkspaceInvitationEmail(String toEmail, String workspaceName, String inviterUsername, String message);

    // F03 C1/C2 bước 8: báo cho người mời biết lời mời đã được chấp nhận/từ chối.
    void sendWorkspaceInvitationRespondedEmail(String toEmail, String workspaceName, String targetUsername, boolean accepted);

    /** An invitation into an agency (V109): the same mail as the folder one, in agency words. */
    void sendAgencyInvitationEmail(String toEmail, String agencyName, String inviterUsername, String message);

    void sendAgencyInvitationRespondedEmail(String toEmail, String agencyName, String targetUsername, boolean accepted);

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
     * @param brand     OC F1 (BG6) — agency của link; xem {@link MailBrand}
     */
    void sendGuestSubscriptionPin(String toEmail, String pin, String shareName, MailBrand brand);

    /** F09 D3 — mã xác minh email đăng ký nhận thông báo trên client portal. Cùng khuôn PIN với
     * {@link #sendGuestSubscriptionPin}, nhưng KHÔNG log mã (cùng lý do D8 của F08). */
    void sendPortalNotifyPin(String toEmail, String pin, String clientDisplayName, MailBrand brand);

    /**
     * F12 msg#16-17 — thư thông báo TỨC THÌ, mẫu CHUNG. Chỉ dùng bởi những loại chưa từng có mẫu thư
     * riêng (hai loại hạn chót của cron). 5 chỗ retrofit của F12 giữ nguyên mẫu thư riêng của chúng
     * ({@link #sendTaskAssignedEmail}, {@link #sendWorkspaceInvitationEmail}, …) và chỉ đi thêm qua
     * {@code NotificationEmailGate} — xem javadoc interface đó.
     *
     * <p>{@code title}/{@code body} là chuỗi tiếng Việt ĐÃ render sẵn trên chính dòng
     * {@code Notification}, không phải khoá i18n.
     */
    void sendNotificationEmail(String toEmail, String title, String body, String unsubscribeUrl);

    /**
     * F12 msg#64-66 — thư digest gom nhiều thông báo, gửi bởi cron theo giờ/ngày.
     *
     * <p><b>{@code lines} là {@code List<String>} chứ không phải một kiểu của module {@code notification}</b>,
     * và đó là ràng buộc kiến trúc chứ không phải sự lười: {@code EmailService} sống trong module
     * {@code auth}, một module NỀN mà {@code notification} phụ thuộc vào. Cho nó nhận
     * {@code List<Notification>} sẽ đóng vòng {@code auth → notification → auth} mà Spring Modulith từ
     * chối thẳng. Việc dựng từng dòng chữ ({@code buildTemplateParams} của diagram) vì thế ở lại đúng
     * chỗ diagram đặt nó — trong module {@code notification}.
     *
     * @param digestMode {@code HOURLY} hoặc {@code DAILY}, chỉ để chọn câu mở đầu
     */
    void sendNotificationDigestEmail(String toEmail, String digestMode, java.util.List<String> lines,
                                     String unsubscribeUrl);

    /**
     * F14 msg#29 — báo khách có hoá đơn mới, fire-and-forget ngay sau khi {@code createInvoiceRecord}
     * commit. <b>KHÔNG đi qua {@code NotificationEmailGate}</b> — gate đó scope theo {@code Notification.userId}
     * + {@code NotificationPreference}, còn đây là thư gửi thẳng cho khách (không có {@code User.id} nào
     * trong hệ thống), cùng hình dạng hai thư {@link #sendGuestSubscriptionPin}/{@link #sendPortalNotifyPin} (và
     * {@link #sendClientMessageEmail}) vốn đã bypass gate đó một cách CẤU TRÚC, không phải một ngoại lệ.
     *
     * @param totalDue tổng tiền đã chốt lúc phát hành ({@code Invoice.totalDue}), KHÔNG tính lại.
     * @param currency lấy từ {@code billingSnapshot.currency} — có thể null (xem cách xử lý null ở
     *                 {@code OpenPdfInvoiceRenderer.amount}, cùng quy tắc "thiếu thì in số trần").
     */
    void sendInvoiceCreatedEmail(String toEmail, String invoiceNumber, java.math.BigDecimal totalDue, String currency,
                                 MailBrand brand);

    /**
     * VX-D28 — a guest invited to one project: which project, from which agency, what the link lets them do and
     * until when. Sent straight to someone with no account (like {@link #sendInvoiceCreatedEmail}), so it doesn't go
     * through {@code NotificationEmailGate}. {@code portalUrl} carries the link's token — the only copy the guest
     * gets, so it's never logged by the real sender.
     *
     * @param expiresAt null = the link doesn't expire
     * @param brand     OC F1 (BG6) — the inviting agency; its name heads the subject and body in every mode
     */
    void sendProjectGuestInvitationEmail(String toEmail, String projectName, String roleLabel,
                                         String portalUrl, java.time.LocalDateTime expiresAt, MailBrand brand);

    /**
     * Status automation v2 W5-C — one client message (invite, ready for review, feedback received, ...) to a person with
     * no account. The English copy is rendered by {@code clientchannel} ({@code ClientMessageTexts}); this method only
     * escapes it into HTML, adds the button and the unsubscribe footer, and sends it from the agency's sender
     * ({@link MailBrand}, white-label aware).
     *
     * <p><b>NOT {@code @Async}, unlike every other method here — on purpose.</b> The client channel layer records each
     * delivery as SENT or FAILED, so it must see the outcome: a refusal throws {@link EmailDeliveryException} to the
     * caller. That caller already runs after the business transaction committed, so nothing user-facing waits on it.
     *
     * @param paragraphs     plain text, one paragraph each — escaped here
     * @param actionUrl      the button's link (may carry a personal token — never logged by the real sender); optional
     * @param footnote       small print under the button; optional
     * @param unsubscribeUrl required: every client email carries one
     */
    void sendClientMessageEmail(String toEmail, String subject, java.util.List<String> paragraphs, String actionLabel,
                                String actionUrl, String footnote, String unsubscribeUrl, MailBrand brand);
}
