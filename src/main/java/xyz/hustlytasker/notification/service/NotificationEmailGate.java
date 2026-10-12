package xyz.hustlytasker.notification.service;

import xyz.hustlytasker.notification.entity.Notification;

import java.util.function.Consumer;

/**
 * F12 msg#10-17 — {@code NotificationEmailLib.maybeSendNotificationEmail(notification, email)}.
 *
 * <p>Cổng DUY NHẤT được phép gửi email cho một dòng {@code Notification}. Trước F12 không có cổng nào:
 * mọi {@code emailService.sendXxxEmail(...)} đi kèm một thông báo đều bắn vô điều kiện, nên
 * {@code NotificationPreference} — một bảng có sẵn trong baseline từ đầu — không có tác dụng ở đâu cả.
 *
 * <h2>Phạm vi retrofit (quyết định của user, 2026-08-30)</h2>
 * Câu hỏi MỞ của checklist Giai đoạn A ("gác 5 call site đã ghép cặp, hay chỉ gác 2 loại cron mới")
 * được chốt là <b>gác cả 5</b>:
 * <ul>
 *   <li>{@code TaskServiceImpl.sendAssignmentEvent} — thư giao task cho editor mới</li>
 *   <li>{@code TaskServiceImpl.sendAssignmentNotificationAndEmail} — thư giao task lúc tạo/nhập lô</li>
 *   <li>{@code TaskServiceImpl.sendDeliveryOrStartEvents} nhánh COMPLETED — thư hoàn tất kèm tiền công</li>
 *   <li>{@code WorkspaceInvitationServiceImpl.notifyTarget} — thư mời tham gia workspace</li>
 *   <li>{@code WorkspaceInvitationServiceImpl.notifyInviterOfResponse} — thư báo đã chấp nhận/từ chối</li>
 * </ul>
 * Sau pha này, "tắt email" trên trang cài đặt THẬT SỰ có hiệu lực với mọi email do một thông báo sinh
 * ra. Con số "~9+ call site" mà checklist Giai đoạn A ước lượng là ĐẾM THỪA: nó gộp cả
 * {@code sendGuestSubscriptionPin}/{@code sendGuestAssetReadyEmail} (W5: nay là client message)/{@code sendPortalNotifyPin}, ba
 * thư gửi tới người KHÔNG có tài khoản trong hệ thống — họ không có {@code userId}, không có dòng
 * {@code NotificationPreference} nào, và đường huỷ đăng ký của họ là
 * {@code GuestSubscription.unsubscribeToken} (F08 D3) chứ không phải cổng này. Chúng KHÔNG thuộc phạm
 * vi retrofit vì về mặt cấu trúc không đi qua được cổng này, không phải vì được miễn.
 *
 * <h2>Vì sao là callback chứ không phải một mẫu thư chung</h2>
 * {@link #maybeSend(Notification, Consumer)} nhận một {@code Consumer<String>} được gọi với địa chỉ
 * email ĐÃ resolve. Nhờ vậy 5 chỗ retrofit giữ NGUYÊN mẫu thư riêng của chúng
 * ({@code sendTaskAssignedEmail}, {@code sendWorkspaceInvitationEmail}, …) — retrofit chỉ THÊM lớp
 * gác, không đổi một chữ nào trong nội dung thư người dùng đang nhận. Thay 5 mẫu thư đó bằng một mẫu
 * chung sẽ là một thay đổi sản phẩm lén lút núp dưới danh nghĩa "thêm preference".
 *
 * <h2>Module boundary</h2>
 * Cổng này resolve {@code userId → User.email} bằng {@code UserRepository} (cạnh {@code user::entity} +
 * {@code user::repository} trong {@code notification/package-info.java}) — {@code Notification} chỉ lưu
 * {@code userId} và KHÔNG bảng nào của F12 mang địa chỉ email. Diagram giấu điều này vì
 * {@code maybeSendNotificationEmail} của nó được caller đưa sẵn địa chỉ.
 */
public interface NotificationEmailGate {

    /**
     * msg#10-17 — quyết định có gửi email cho {@code notification} hay không, và gửi bằng
     * {@code emailSender} nếu có.
     *
     * <p>Thứ tự gác, đúng bốn nhánh {@code alt} của diagram:
     * <ol>
     *   <li>resolve {@code userId → email}; không tra được thì bỏ qua (không phải lỗi của người gọi)</li>
     *   <li>msg#11 — {@code emailEnabled = false} HOẶC {@code emailDigestMode = OFF} → bỏ qua.
     *       Nhánh này KHÔNG có bypass: đó là chỗ người dùng nói "đừng gửi cho tôi", và
     *       {@code BYPASS_CONFIG} chỉ được phép vượt qua cách GOM thư, không được vượt qua lời từ chối.</li>
     *   <li>msg#12 — mode là {@code HOURLY}/{@code DAILY} và loại này không {@code bypassDigest} → bỏ
     *       qua, cron digest sẽ nhặt sau</li>
     *   <li>msg#13 — đang trong giờ im lặng và loại này không {@code bypassQuietHours} → bỏ qua</li>
     *   <li>msg#14 — CAS {@code claimForEmail}; thua thì msg#15 {@code SKIP tránh gửi trùng}</li>
     *   <li>msg#16-17 — gọi {@code emailSender}. Nếu nó ném ngay tại chỗ, quyền tuyển được NHẢ LẠI
     *       ({@code emailSentAt} về null) để cron digest còn cơ hội gửi lại.</li>
     * </ol>
     *
     * @param notification dòng đã được lưu VÀ FLUSH xuống DB — {@code claimForEmail} là một câu UPDATE
     *                     theo id, một dòng còn nằm trong persistence context chưa flush thì update
     *                     trúng 0 dòng và mọi email im lặng biến mất
     * @param emailSender  được gọi với địa chỉ email đã resolve, chỉ khi mọi cửa đều mở
     * @return {@code true} nếu {@code emailSender} thật sự được gọi
     */
    boolean maybeSend(Notification notification, Consumer<String> emailSender);

    /**
     * Bản rút gọn dùng mẫu thư thông báo CHUNG ({@code EmailService.sendNotificationEmail} —
     * {@code title}/{@code body} của chính dòng đó kèm link huỷ nhận). Dùng bởi
     * {@link NotificationActionsService#createInternal} và cron hạn chót, tức những chỗ chưa từng có
     * mẫu thư riêng.
     */
    boolean maybeSend(Notification notification);
}
