package xyz.hustlytasker.notification.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationPreference;
import xyz.hustlytasker.notification.repository.NotificationPreferenceRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.util.NotificationUnsubscribeTokenUtil;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * F12 cụm 4, msg#58-68 — {@code NotificationEmailLib.sendDigestEmails(mode)}.
 *
 * <h2>Vì sao là {@code @Scheduled} nội bộ chứ không phải {@code GET /api/cron/send-digest}</h2>
 * Quyết định D1 (2026-08-28): msg#58-60 vẽ một cổng HTTP có {@code CRON_SECRET} vì hệ Next.js cũ chạy
 * trên Vercel Cron, thứ chỉ gọi được vào bằng HTTP. Trên VPS + Caddy này KHÔNG có gì đóng vai trò đó, và
 * mọi cron của dự án đều là {@code @Scheduled} nội bộ. Dựng một endpoint không ai gọi, có bí mật không ai
 * giữ, là thêm bề mặt tấn công để mô phỏng một kiến trúc không tồn tại ở đây.
 *
 * <p><b>Cập nhật 2026-09-02 (F16 D1).</b> Câu trước đây ở đây — "{@code CRON_SECRET} trong {@code .env} vì
 * thế vẫn chưa có dòng code nào đọc" — giờ đã SAI theo nghĩa đen: F16 D1 tái xác nhận quyết định này
 * (lần thứ hai, sau F12-D1) và <b>đã xoá hẳn {@code CRON_SECRET} khỏi {@code .env} và {@code env.example}</b>,
 * đóng {@code OPEN_ITEMS.md} H13. Lý lẽ ở trên vẫn nguyên giá trị; chỉ có cái biến môi trường là không còn.
 * Nhu cầu "chạy thủ công một lượt cron" nếu phát sinh thật thì đi qua <b>H15</b> (Actuator giới hạn nội bộ /
 * Spring Shell / JMX), <b>không</b> qua một HTTP endpoint công khai mới.
 *
 * <h2>Chạy phút thứ 5, không phải phút thứ 0</h2>
 * {@code TaskDeadlineScheduler} chạy đúng phút 0 và TẠO thông báo hạn chót. Chạy digest cùng lúc là
 * một cuộc đua vô ích: thông báo sinh ra lúc 10:00:03 sẽ trượt lượt digest 10:00:00 và phải chờ tới
 * 11:00. Năm phút là đủ để lượt quét hạn chót xong hẳn.
 *
 * <h2>Thứ tự đọc-lô → gửi → đánh dấu: giữ NGUYÊN theo diagram (quyết định của user, 2026-08-30)</h2>
 * B-4 của Giai đoạn B đã ghi rõ hệ quả và nó vẫn đúng: giữa lúc {@code findUndeliveredForDigest} đọc lô
 * và lúc email đi xong, đường realtime vẫn có thể tuyển và gửi cùng một dòng, nên một thông báo có thể
 * xuất hiện trong CẢ thư tức thì lẫn thư digest. Vế {@code emailSentAt is null} trong
 * {@code markEmailDelivered} chỉ giữ cho MỐC THỜI GIAN của lần gửi đầu không bị ghi đè, nó không đóng
 * được cửa sổ đó. Phương án đóng hẳn (tuyển TRƯỚC khi gửi, nhả lại nếu hỏng) đã được cân nhắc và
 * KHÔNG chọn — cái giá của nó là một lô 50 dòng bị tuyển rồi mà email hỏng ở giữa sẽ mất cả 50 nếu
 * việc nhả cũng hỏng, còn cái giá của phương án đang dùng là một lá thư trùng. Ghi lại ở đây để lần
 * sau ai đó thấy "bug gửi trùng" thì biết nó là một đánh đổi đã cân, không phải một thiếu sót.
 *
 * <h2>Cô lập lỗi ở mức TỪNG NGƯỜI</h2>
 * Không có {@code @Transactional} ở mức lượt quét — đúng khuôn {@code WorkspaceHardDeleteScheduler} và
 * {@code TaskDeadlineScheduler}: một người có dữ liệu hỏng không được làm rollback cả lượt. Transaction
 * thật nằm trong {@code markEmailDelivered} ({@code @Transactional} trên chính câu {@code @Modifying}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationDigestScheduler {

    /** OC E1 — tên khoá {@code ScheduledJobLock}: hai instance chạy digest song song là hai lá thư cho cùng người. */
    public static final String LOCK_DIGEST = "notification.digest";

    /** msg#61 — "và DAILY nếu UTC hour = 1". Giữ nguyên UTC theo diagram; 01:00 UTC = 08:00 giờ VN. */
    private static final int DAILY_DIGEST_UTC_HOUR = 1;

    private final NotificationRepository notificationRepository;
    private final NotificationPreferenceRepository preferenceRepository;
    private final UserRepository userRepository;
    private final EmailService emailService;
    private final NotificationUnsubscribeTokenUtil unsubscribeTokenUtil;
    /** F05 A9 — xem javadoc cùng field ở {@code NotificationEmailGateImpl}. */
    private final Clock clock;
    private final ScheduledJobLock jobLock;

    /** msg#64 vẽ "up to 50". Cấu hình được để một lượt vá gấp không phải build lại. */
    @Value("${app.notification.digest-batch-size:50}")
    private int digestBatchSize;

    @Value("${app.notification.quiet-hours-zone:Asia/Ho_Chi_Minh}")
    private String quietHoursZone;

    @Value("${app.notification.web-base-url:http://localhost:3000}")
    private String webBaseUrl;

    /**
     * UX core-flow D13: who may still be told about a task (answered by the task module). Optional so the tests that build
     * this scheduler by hand keep their constructor; unset = every row is emailed, as before.
     */
    private xyz.hustlytasker.notification.service.TaskNoticeAudience taskNoticeAudience;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTaskNoticeAudience(xyz.hustlytasker.notification.service.TaskNoticeAudience taskNoticeAudience) {
        this.taskNoticeAudience = taskNoticeAudience;
    }

    @Scheduled(cron = "0 5 * * * ?")
    public void sendDigestEmails() {
        jobLock.runExclusive(LOCK_DIGEST, () -> {
            sendDigest(EmailDigestMode.HOURLY);
            if (LocalDateTime.now(clock.withZone(ZoneOffset.UTC)).getHour() == DAILY_DIGEST_UTC_HOUR) {
                sendDigest(EmailDigestMode.DAILY);
            }
        });
    }

    /**
     * Package-private, KHÔNG private: {@link #sendDigestEmails()} chỉ chạy nhánh {@code DAILY} khi giờ UTC
     * bằng 1, nên gọi qua cửa đó thì test hoặc phải giả lập đồng hồ cho đúng một giờ trong ngày, hoặc phải
     * bỏ hẳn việc kiểm nhánh DAILY. Mở tới mức package cho phép ghim TỪNG chế độ một cách tất định, còn
     * bản thân cái cổng giờ-UTC vẫn được ghim riêng qua {@code Clock} tiêm được ở trên.
     */
    void sendDigest(String mode) {
        // msg#62 — CẢ HAI vế: emailDigestMode = mode VÀ emailEnabled = true. Thiếu vế thứ hai thì một
        // người đã bấm link huỷ nhận (msg#71 chỉ đặt emailEnabled = false, không đụng mode) vẫn nhận
        // digest mỗi giờ. Bộ lọc đó nằm trong chính câu query, xem NotificationPreferenceRepository.
        List<NotificationPreference> subscribers = preferenceRepository.findDigestSubscribers(mode);
        if (subscribers.isEmpty()) {
            return;
        }

        int sent = 0;
        int skippedQuietHours = 0;
        int empty = 0;
        for (NotificationPreference pref : subscribers) {
            try {
                switch (sendDigestTo(pref, mode)) {
                    case SENT -> sent++;
                    case SKIPPED_QUIET_HOURS -> skippedQuietHours++;
                    case NOTHING_TO_SEND -> empty++;
                }
            } catch (Exception e) {
                log.error("[CRON F12] Digest {} hỏng cho userId={} — bỏ qua một người, lượt quét tiếp tục",
                        mode, pref.getUserId(), e);
            }
        }
        // msg#68 vẽ "200 kèm counts". Không có HTTP response trong hình dạng @Scheduled (D1), nên các
        // con số đó đi vào log — đó là chỗ duy nhất còn lại để biết một lượt quét đã làm gì.
        log.info("[CRON F12] Digest {} xong: {} người nhận thư, {} bị hoãn vì giờ im lặng, {} không có gì mới",
                mode, sent, skippedQuietHours, empty);
    }

    private enum Outcome { SENT, SKIPPED_QUIET_HOURS, NOTHING_TO_SEND }

    /** D13 — the rows this person may still be told about: rows without a task, and rows of a task whose folder has them. */
    private List<Notification> withoutRemovedTasks(String userId, List<Notification> batch) {
        if (taskNoticeAudience == null) {
            return batch;
        }
        java.util.Map<String, Boolean> byTask = new java.util.HashMap<>();
        return batch.stream()
                .filter(n -> n.getTaskId() == null
                        || byTask.computeIfAbsent(n.getTaskId(), taskId -> taskNoticeAudience.mayBeTold(userId, taskId)))
                .toList();
    }

    private Outcome sendDigestTo(NotificationPreference pref, String mode) {
        // msg#63 — giờ im lặng thì HOÃN, không phải bỏ. Không đụng emailSentAt nên đúng những dòng này
        // sẽ được lượt quét sau (ngoài giờ im lặng) nhặt lại. BYPASS_CONFIG cố ý KHÔNG áp ở đây: một
        // loại được phép vượt giờ im lặng đã đi đường realtime rồi (cổng email cho nó vượt cả hai cửa),
        // nên nó không còn nằm trong lô chưa gửi này nữa.
        if (isInQuietHours(pref.getQuietHoursStart(), pref.getQuietHoursEnd())) {
            return Outcome.SKIPPED_QUIET_HOURS;
        }

        // msg#64 — tối đa `digestBatchSize` dòng, CŨ TRƯỚC. Phần vượt trần bị đẩy sang lượt sau là phần
        // MỚI nhất; xem javadoc findUndeliveredForDigest.
        // UX core-flow BE-FU (CO-19): a row marked in-app only (B3, the client's /r/ comment — owner decision D8 "no
        // email") is never in the batch: the query leaves it out, so it neither goes out nor holds the cap.
        List<Notification> batch = notificationRepository.findUndeliveredForDigest(
                pref.getUserId(), PageRequest.of(0, digestBatchSize));
        if (batch.isEmpty()) {
            return Outcome.NOTHING_TO_SEND;
        }

        Optional<User> user = userRepository.findById(pref.getUserId());
        if (user.isEmpty() || user.get().getEmail() == null || user.get().getEmail().isBlank()) {
            // Không resolve được địa chỉ thì KHÔNG đánh dấu đã gửi: để nguyên emailSentAt = null cho
            // lượt sau, thay vì âm thầm nuốt mất cả lô của người này.
            log.warn("[CRON F12] Không resolve được email của userId={} — giữ nguyên {} dòng chưa gửi",
                    pref.getUserId(), batch.size());
            return Outcome.NOTHING_TO_SEND;
        }

        // UX core-flow D13: a row written while the person was on the task's folder is not emailed once they have been
        // removed from it (or from the agency) or locked. It is marked with the batch below, so it never comes back and
        // never holds the cap; it stays in the bell as it was.
        List<Notification> shown = withoutRemovedTasks(pref.getUserId(), batch);
        if (shown.isEmpty()) {
            notificationRepository.markEmailDelivered(
                    batch.stream().map(Notification::getId).toList(), LocalDateTime.now(clock));
            return Outcome.NOTHING_TO_SEND;
        }

        // msg#66 buildTemplateParams — dựng lại từ title/body ĐÃ render sẵn trên chính dòng đó, KHÔNG
        // đọc `metadata` và KHÔNG tra ngược lại Task nguồn (checklist §1). Đây cũng là chỗ nội dung
        // phải ở lại module `notification`: EmailService sống trong module `auth`, cho nó nhận
        // List<Notification> sẽ đóng vòng auth → notification → auth.
        List<String> lines = shown.stream()
                .map(n -> n.getTitle() + " — " + n.getBody())
                .toList();

        emailService.sendNotificationDigestEmail(
                user.get().getEmail(), mode, lines,
                webBaseUrl + "/notifications/unsubscribe?token=" + unsubscribeTokenUtil.mint(pref.getUserId()));

        // msg#67 — đánh dấu cả lô. Vế `emailSentAt is null` trong câu UPDATE vẫn cần dù đầu vào vừa
        // được lọc: xem khối "thứ tự" ở javadoc class.
        notificationRepository.markEmailDelivered(
                batch.stream().map(Notification::getId).toList(), LocalDateTime.now(clock));
        return Outcome.SENT;
    }

    /**
     * Bản sao có chủ đích của {@code NotificationEmailGateImpl.isInQuietHours} — cùng ba nhánh, cùng
     * quy ước cận (bao gồm {@code start}, không bao gồm {@code end}), cùng múi giờ cấu hình.
     *
     * <p>Không tách ra thành một tiện ích dùng chung vì cả hai đều là 5 dòng đọc thẳng, và một helper
     * tĩnh nhận thêm tham số {@code zone} sẽ dài hơn chính nó. Điều PHẢI giữ là hai chỗ này không được
     * trôi lệch nhau: một cái tính "đang im lặng" khác cái kia nghĩa là thư bị hoãn ở đường này rồi
     * bắn ở đường kia. Sửa một chỗ thì sửa cả hai — Giai đoạn D ghim cả hai bằng test.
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
}
