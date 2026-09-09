package xyz.hustlytasker.notification.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationPreference;
import xyz.hustlytasker.notification.repository.NotificationPreferenceRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationBypassConfig;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.notification.util.NotificationUnsubscribeTokenUtil;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * F12 msg#10-17 — bản cài của {@link NotificationEmailGate}. Xem javadoc interface cho phạm vi retrofit
 * và lý do dùng callback.
 *
 * <h2>Múi giờ của "giờ im lặng" — câu hỏi Giai đoạn B để mở, trả lời ở đây</h2>
 * {@code NotificationPreference} javadoc ghi thẳng: bảng không có cột timezone, diagram không vẽ múi giờ
 * nào, nên "so giờ hiện tại theo múi nào" là câu hỏi chưa trả lời. Trả lời của Giai đoạn C: một múi giờ
 * CẤU HÌNH CẤP ỨNG DỤNG, mặc định {@code Asia/Ho_Chi_Minh}, không phải UTC.
 *
 * <p>Lý do rất cụ thể chứ không phải "sản phẩm tiếng Việt nên chọn giờ Việt Nam": so theo UTC thì một
 * người đặt giờ im lặng 22→7 (ý họ là ban đêm) sẽ được hệ thống hiểu thành 05:00→14:00 giờ Việt Nam —
 * tức im lặng suốt buổi sáng làm việc và bắn thư lúc nửa đêm, đúng NGƯỢC điều họ vừa yêu cầu. Một tính
 * năng làm ngược ý người dùng tệ hơn hẳn một tính năng chưa có. Khi nào {@code User} có cột timezone
 * thật thì thay hằng số này bằng giá trị của từng người; tới lúc đó, một múi giờ đúng cho gần như toàn
 * bộ người dùng tốt hơn một múi giờ sai cho tất cả.
 *
 * <p>Lưu ý là điều này KHÔNG mâu thuẫn với việc digest DAILY gác theo <b>giờ UTC = 1</b> (msg#61, giữ
 * nguyên theo diagram): 01:00 UTC là 08:00 giờ Việt Nam, tức bản digest hằng ngày rơi đúng đầu giờ làm
 * việc. Hai chỗ dùng hai múi giờ khác nhau nhưng cùng cho ra hành vi đúng — ghi lại vì nhìn qua nó
 * giống một chỗ không nhất quán.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationEmailGateImpl implements NotificationEmailGate {

    private final NotificationRepository notificationRepository;
    private final NotificationPreferenceRepository preferenceRepository;
    private final UserRepository userRepository;
    private final EmailService emailService;
    private final NotificationUnsubscribeTokenUtil unsubscribeTokenUtil;
    /**
     * F05 A9 — "bây giờ" tiêm được. Giai đoạn C viết {@code LocalDateTime.now()} trần ở đây và đó là một
     * sai lệch khỏi quy ước đã có của dự án, không phải một lựa chọn: bean {@code Clock} tồn tại CHÍNH VÌ
     * hành vi phụ thuộc thời gian phải kiểm được mà không {@code Thread.sleep}, và giờ im lặng là hành vi
     * phụ thuộc thời gian rõ rệt nhất của cả F12. Giai đoạn D phát hiện lúc chuẩn bị viết test.
     */
    private final Clock clock;

    @Value("${app.notification.quiet-hours-zone:Asia/Ho_Chi_Minh}")
    private String quietHoursZone;

    @Value("${app.notification.web-base-url:http://localhost:3000}")
    private String webBaseUrl;

    /**
     * {@code @Transactional} phải có Ở ĐÂY NỮA, không chỉ trên bản 2 tham số bên dưới: lời gọi ngay sau
     * đây là self-invocation ({@code this.maybeSend(...)}), thứ ĐI THẲNG vào method chứ không qua proxy
     * của Spring, nên annotation của bản kia không có tác dụng khi vào bằng cửa này. Hôm nay mọi caller
     * đều đã ở trong một transaction sẵn nên khác biệt không thấy được — đúng loại bẫy chỉ lộ ra khi có
     * caller thứ N gọi từ ngoài transaction.
     */
    @Override
    @Transactional
    public boolean maybeSend(Notification notification) {
        // F17 D9: thông báo thanh toán KHÔNG có link huỷ đăng ký — đường thoát tường minh, xem NotificationBypassConfig.
        String unsubscribeUrl = NotificationBypassConfig.omitsUnsubscribeLink(notification.getType())
                ? null : buildUnsubscribeUrl(notification.getUserId());
        return maybeSend(notification, email -> emailService.sendNotificationEmail(
                email, notification.getTitle(), notification.getBody(), unsubscribeUrl));
    }

    /**
     * KHÔNG {@code REQUIRES_NEW}. Cám dỗ là chạy CAS trong transaction riêng để {@code clearAutomatically}
     * của nó không đụng tới persistence context của caller — nhưng caller vừa mới INSERT dòng
     * {@code Notification} và CHƯA commit, nên một transaction mới sẽ không nhìn thấy dòng đó,
     * {@code claimForEmail} update trúng 0 dòng, và MỌI email im lặng biến mất. Chạy chung transaction
     * là bắt buộc; cái giá phải trả là caller không được đọc entity đã nạp sau lời gọi này (5 chỗ
     * retrofit đều đặt nó ở câu lệnh cuối, và {@code Task}/{@code Workspace} không có association LAZY
     * nào nên bản đã tách vẫn đọc được).
     */
    @Override
    @Transactional
    public boolean maybeSend(Notification notification, Consumer<String> emailSender) {
        if (notification == null || notification.getId() == null) {
            // Chưa flush thì claimForEmail không có gì để update — hỏng im lặng, nên nói to ở đây.
            log.warn("[F12] Cổng email nhận một Notification chưa được lưu — bỏ qua");
            return false;
        }

        // ---- msg#9-10: resolve userId → email. Không bảng nào của F12 mang địa chỉ email.
        Optional<User> user = userRepository.findById(notification.getUserId());
        if (user.isEmpty() || user.get().getEmail() == null || user.get().getEmail().isBlank()) {
            log.warn("[F12] Không resolve được email của userId={} — bỏ qua gửi thư cho notificationId={}",
                    notification.getUserId(), notification.getId());
            return false;
        }
        String email = user.get().getEmail();

        NotificationPreference pref = preferenceRepository.findByUserId(notification.getUserId()).orElse(null);
        boolean emailEnabled = pref == null || pref.isEmailEnabled();
        String mode = pref == null ? EmailDigestMode.REALTIME : pref.getEmailDigestMode();
        NotificationBypassConfig.Bypass bypass = NotificationBypassConfig.of(notification.getType());

        // ---- msg#11: người dùng đã nói KHÔNG. Nhánh này cố ý không có bypass — xem NotificationBypassConfig.
        if (!emailEnabled || EmailDigestMode.OFF.equals(mode)) {
            log.debug("[F12] msg#11 SKIP notificationId={} — emailEnabled={} mode={}",
                    notification.getId(), emailEnabled, mode);
            return false;
        }

        // ---- msg#12: để dành cho cron digest, TRỪ khi loại này được phép vượt.
        if ((EmailDigestMode.HOURLY.equals(mode) || EmailDigestMode.DAILY.equals(mode)) && !bypass.digest()) {
            log.debug("[F12] msg#12 SKIP notificationId={} — chờ digest {}", notification.getId(), mode);
            return false;
        }

        // ---- msg#13: giờ im lặng, TRỪ khi loại này được phép vượt.
        if (pref != null && !bypass.quietHours()
                && isInQuietHours(pref.getQuietHoursStart(), pref.getQuietHoursEnd())) {
            log.debug("[F12] msg#13 SKIP notificationId={} — đang giờ im lặng", notification.getId());
            return false;
        }

        // ---- msg#14: CAS. Thua nghĩa là cron digest (hoặc một lượt khác) đã giành trước.
        LocalDateTime claimedAt = LocalDateTime.now(clock);
        if (notificationRepository.claimForEmail(notification.getId(), claimedAt) == 0) {
            // msg#15 SKIP tránh gửi trùng — trạng thái BÌNH THƯỜNG, không phải lỗi.
            log.debug("[F12] msg#15 SKIP notificationId={} — đã có đường khác tuyển mất", notification.getId());
            return false;
        }

        // ---- msg#16-17
        try {
            emailSender.accept(email);
            return true;
        } catch (RuntimeException e) {
            // Nhả lại quyền tuyển. Đường bình thường không tới đây (EmailService là @Async nên đã
            // return trước khi Resend được gọi), nhưng nếu chính việc dispatch async hỏng — hoặc test
            // gọi thẳng bản đồng bộ — thì giữ nguyên emailSentAt sẽ khiến dòng này KHÔNG BAO GIỜ được
            // gửi lại: cron digest lọc theo đúng "emailSentAt is null".
            notificationRepository.releaseEmailClaim(notification.getId());
            log.error("[F12] Gửi thư cho notificationId={} hỏng ngay tại chỗ — đã nhả lại quyền tuyển",
                    notification.getId(), e);
            return false;
        }
    }

    /**
     * {@code NotificationEmailLib.-isInQuietHours(start, end)}.
     *
     * <p>Ba trường hợp, và cái thứ ba là cái dễ quên: {@code start > end} là khoảng VẮT QUA NỬA ĐÊM
     * (22→7), hợp lệ và không phải dữ liệu hỏng — {@code NotificationPreference} javadoc đã ghi rõ. Viết
     * so sánh theo kiểu {@code h >= start && h < end} một cách ngây thơ thì đúng cái khoảng ban đêm mà
     * người ta thật sự muốn đặt lại không bao giờ khớp.
     *
     * <p>Cận: bao gồm giờ {@code start}, KHÔNG bao gồm giờ {@code end} — 22→7 là im lặng từ 22:00:00 tới
     * 06:59:59. Bao gồm cả hai đầu sẽ làm 22→7 im lặng tới hết 07:59.
     *
     * <p>{@code start == end} trả về {@code false} (không có giờ im lặng), không phải "im lặng cả ngày":
     * một khoảng rỗng là cách diễn đạt tự nhiên hơn cho hai giá trị bằng nhau, và "im lặng 24/24" đã có
     * cách nói tường minh rồi ({@code emailEnabled = false} hoặc mode {@code OFF}).
     */
    boolean isInQuietHours(Integer start, Integer end) {
        if (start == null || end == null || start.equals(end)) {
            return false;
        }
        int hour = LocalDateTime.now(clock.withZone(ZoneId.of(quietHoursZone))).getHour();
        return start < end
                ? (hour >= start && hour < end)
                : (hour >= start || hour < end);
    }

    /**
     * Link trỏ tới TRANG của frontend, không phải endpoint API — cùng quyết định user đã chốt cho F08 D3
     * (2026-08-26): {@code GET} chỉ xem trước, {@code POST} mới huỷ, nên link trong thư phải dẫn tới chỗ
     * có nút bấm. Xem javadoc {@code NotificationController}.
     */
    String buildUnsubscribeUrl(String userId) {
        return webBaseUrl + "/notifications/unsubscribe?token=" + unsubscribeTokenUtil.mint(userId);
    }
}
