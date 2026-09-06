package xyz.hustlytasker.analytics.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.analytics.dto.response.LivePresenceResponse;
import xyz.hustlytasker.analytics.entity.AnalyticsSession;
import xyz.hustlytasker.analytics.entity.PresenceStatus;
import xyz.hustlytasker.analytics.entity.UserPresence;
import xyz.hustlytasker.analytics.repository.AnalyticsSessionRepository;
import xyz.hustlytasker.analytics.repository.UserPresenceRepository;
import xyz.hustlytasker.analytics.service.HeartbeatCommand;
import xyz.hustlytasker.analytics.service.PresenceService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * P4 Giai đoạn B — {@code pingHeartbeat} + {@code getLivePresence}.
 *
 * <h2>Cửa sổ thời gian đọc bean {@code Clock}, không {@code LocalDateTime.now()} trần</h2>
 * Ràng buộc thường trực của repo ({@code D8}): không có {@code Clock} thì không test được cửa sổ 5
 * phút mà không {@code Thread.sleep}, và một test ngủ 5 phút thì không ai chạy.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PresenceServiceImpl implements PresenceService {

    /**
     * {@code B7} — cửa sổ hiển thị của {@code LivePresenceBoard}, hệ cũ:
     * {@code new Date(Date.now() - 5 * 60 * 1000)}.
     *
     * <p>⚠️ Đây là hằng số <b>người dùng quan sát được</b> (ô "đang online" của ai còn hiện), không
     * phải tham số nội bộ — §1.1 cấm đổi nó mà không có quyết định sản phẩm.
     */
    static final int LIVE_WINDOW_MINUTES = 5;

    private final UserPresenceRepository userPresenceRepository;
    private final AnalyticsSessionRepository analyticsSessionRepository;
    private final AnalyticsCallerGuard callerGuard;
    private final RateLimitService rateLimitService;
    private final Clock clock;

    /**
     * {@code B4} + {@code B5} + {@code B6}.
     *
     * <h2>Thứ tự ba bước không được đảo</h2>
     * <ol>
     *   <li><b>Rate limit trước</b> ({@code B6}/{@code D6}) — nếu kiểm sau khi ghi thì trần không
     *       chặn được gì, chỉ đếm sau khi thiệt hại đã xảy ra.</li>
     *   <li><b>Kẹp tập giá trị</b> ({@code B5}) trước khi chạm DB.</li>
     *   <li><b>Ghi</b> — {@code save()} trên khoá {@code userId} là upsert, đúng hình dạng
     *       {@code prisma.userPresence.upsert({ where: { userId } })} của hệ cũ.</li>
     * </ol>
     *
     * <h2>Guard "tài khoản còn sống" đã có sẵn, không cần thêm ở đây</h2>
     * Hệ cũ phải tự thêm ({@code AUDIT HT-033 fix}, {@code tracking-actions.ts:88-93}): phiên của nó
     * không đọc DB nên một tài khoản <b>đã bị khoá</b> vẫn ghi được hiện diện và vẫn hiện "đang hoạt
     * động" trước mắt admin — vừa sai sự thật, vừa che mất việc lệnh khoá đã có hiệu lực hay chưa.
     * Ở bản Java, {@code JwtAuthenticationFilter} load {@code User} từ DB và kiểm khoá tài khoản +
     * {@code sessionVersion} trước khi request tới được đây, nên điều kiện đó đã đúng theo cấu trúc.
     * <b>Đừng gỡ ghi chú này</b>: nếu ngày nào đó filter thôi đọc DB, lỗ của hệ cũ quay lại y nguyên.
     */
    @Override
    @Transactional
    public void heartbeat(HeartbeatCommand command) {
        String userId = command.userId();
        if (!rateLimitService.isPresenceHeartbeatAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        String normalized = command.status() == null
                ? "" : command.status().trim().toUpperCase(Locale.ROOT);
        PresenceStatus parsed;
        try {
            parsed = PresenceStatus.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            // B5: BUSY/OFFLINE nằm trong union type của hệ cũ nhưng KHÔNG UI nào gửi (P4-5, D3).
            // Từ chối bằng một mã lỗi nói rõ giá trị nào được nhận, thay vì ghi im lặng một trạng
            // thái không màn hình nào hiển thị.
            throw new AppException(ErrorCode.PRESENCE_STATUS_INVALID);
        }

        UserPresence presence = userPresenceRepository.findById(userId)
                .orElseGet(() -> UserPresence.builder().userId(userId).build());
        LocalDateTime now = LocalDateTime.now(clock);
        presence.setStatus(parsed.name());
        presence.setLastHeartbeat(now);
        userPresenceRepository.save(presence);

        upsertAnalyticsSession(command, now);
    }

    /**
     * {@code G3} — msg#8: {@code opt [có cookie tracking_session_id] → session.upsert(ip country
     * city endTime)}.
     *
     * <h2>Nhánh này là TUỲ CHỌN và im lặng khi vắng mặt</h2>
     * Không có {@code trackingSessionId} thì không có phiên phân tích nào để cập nhật — nhịp tim vẫn
     * được ghi và endpoint vẫn trả 200. Đó là hình dạng {@code opt} của diagram, không phải một lối
     * bỏ sót lỗi.
     *
     * <h2>⚠️ Kiểm quyền sở hữu TRƯỚC khi ghi đè — lỗ hổng duy nhất việc tách bảng không tự đóng</h2>
     * Khoá chính của {@code AnalyticsSession} do <b>client</b> cấp. Hệ cũ
     * ({@code tracking-actions.ts:120-135}) {@code upsert where { id: trackingId }} mà <b>không</b>
     * kiểm hàng đó thuộc về ai: bắt được id của người khác là ghi đè được {@code endTime}/
     * {@code ipAddress} của họ, và từ Giai đoạn F trở đi là <b>gắn được sự kiện vào phiên của họ</b>.
     * Bản vá {@code AUDIT R1 — HIGH fix #16} chỉ vá đường {@code userId} (tham số client), bỏ sót
     * đúng cái khoá này ({@code P4-27}).
     *
     * <p>Luật ở đây: hàng đã tồn tại mà {@code userId} khác người gọi ⇒ ném
     * {@code ANALYTICS_SESSION_OWNER_MISMATCH}, KHÔNG âm thầm tạo hàng mới và cũng không âm thầm bỏ
     * qua. Bỏ qua im lặng sẽ làm client hợp lệ tưởng phiên của mình đang được ghi.
     *
     * <p>Hàng cũ có {@code userId = null} (di trú từ {@code "Session"}, hoặc một hàng của người dùng
     * đã bị xoá — FK {@code ON DELETE SET NULL}) cũng KHÔNG được nhận: một id vô chủ mà ai nhặt được
     * cũng ghi đè được là đúng cùng một lỗ, chỉ chậm hơn một nhịp.
     *
     * <h2>{@code profileId} được làm mới mỗi nhịp, có chủ đích</h2>
     * Người dùng đổi profile giữa lượt duyệt là chuyện bình thường (một tài khoản ở nhiều profile).
     * Phiên phân tích khi đó thuộc về profile <b>đang</b> chọn — cùng cách bảng hiện diện luôn phản
     * ánh trạng thái mới nhất chứ không phải trạng thái lúc tạo hàng.
     *
     * <h2>{@code countryCode}/{@code city} KHÔNG được ghi</h2>
     * Diagram vẽ chúng trong msg#8 và bản port cố ý bỏ — xem javadoc {@code AnalyticsSession}: nguồn
     * duy nhất khả dụng là header người gọi tự khai, tức đúng lỗ {@code AUDIT HT-002} đổi tên cột.
     * Ghi nợ ở {@code OPEN_ITEMS} (nguồn GeoIP là quyết định sản phẩm + dữ liệu cá nhân).
     */
    private void upsertAnalyticsSession(HeartbeatCommand command, LocalDateTime now) {
        String sessionId = command.trackingSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }

        AnalyticsSession session = analyticsSessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            session = AnalyticsSession.builder()
                    .id(sessionId)
                    .userId(command.userId())
                    .startTime(now)
                    .build();
        } else if (!command.userId().equals(session.getUserId())) {
            throw new AppException(ErrorCode.ANALYTICS_SESSION_OWNER_MISMATCH);
        }

        session.setProfileId(command.activeProfileId());
        session.setIpAddress(command.ipAddress());
        session.setUserAgent(command.userAgent());
        session.setEndTime(now);
        session.setDurationSec((int) Duration.between(session.getStartTime(), now).toSeconds());
        analyticsSessionRepository.save(session);
    }

    /**
     * {@code B7} + {@code D7}.
     *
     * <h2>Hai cổng trả MẢNG RỖNG, không phải lỗi</h2>
     * msg#25–26 vẽ {@code alt [thiếu profileId hoặc caller là CLIENT] → trả mảng rỗng}, và hệ cũ làm
     * đúng thế ({@code getLivePresence}: {@code if (!profileId) return []} rồi
     * {@code if (await callerIsClient(...)) return []}). Đây là <b>hành vi guard</b>, khác hẳn
     * {@code catch} nuốt lỗi DB ở msg#19 — cái đó {@code D4} cấm port vì nó biến "hệ thống hỏng"
     * thành "không có ai online". Lỗi DB ở đây vẫn nổi lên thành lỗi thật.
     *
     * <h2>{@code callerIsClient} có HAI vế, và nay là một bean dùng chung</h2>
     * Rút thành {@link AnalyticsCallerGuard} ở Giai đoạn F, khi hành động thứ HAI cần đúng cổng này
     * (hệ cũ vẫn luôn có đúng một hàm cho cả bốn). Hệ cũ ({@code tracking-actions.ts:153-160}) kiểm
     * cả {@code User.role === 'CLIENT'} <b>và</b>
     * {@code ProfileAccess.role === 'CLIENT'} — một tài khoản có thể là {@code USER} toàn cục nhưng
     * chỉ là {@code CLIENT} trong profile này. Bỏ vế thứ hai là để lọt đúng nhóm người mà bản vá
     * {@code AUDIT HT-034} sinh ra để chặn: khách hàng nhìn thấy dữ liệu nội bộ của nhân sự.
     *
     * <h2>Trục tenant</h2>
     * {@code activeProfileId} đến từ JWT (claim {@code activeProfileId}, do
     * {@code JwtAuthenticationFilter} nạp), <b>không từ path và không từ thân request</b> — nên
     * không có tham số nào để trỏ sang profile của người khác. Đó cũng là lý do đường này không gọi
     * {@code ProfileAccessService.verifyAccess}: người gọi chỉ đọc được profile mà chính token của
     * họ đang chọn. Xem javadoc {@code UserPresenceRepository} về việc bảng này không có trục tenant
     * riêng.
     */
    @Override
    @Transactional(readOnly = true)
    public List<LivePresenceResponse> getLivePresence(String callerUserId, String activeProfileId) {
        if (activeProfileId == null || activeProfileId.isBlank()) {
            return List.of();
        }
        if (callerGuard.callerIsClient(callerUserId, activeProfileId)) {
            return List.of();
        }

        LocalDateTime since = LocalDateTime.now(clock).minusMinutes(LIVE_WINDOW_MINUTES);
        return userPresenceRepository.findLiveByProfileId(activeProfileId, since).stream()
                .map(LivePresenceResponse::fromProjection)
                .toList();
    }

}
