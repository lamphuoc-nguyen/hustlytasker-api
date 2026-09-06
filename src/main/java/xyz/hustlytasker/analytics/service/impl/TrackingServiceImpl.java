package xyz.hustlytasker.analytics.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.analytics.dto.request.TrackEventItem;
import xyz.hustlytasker.analytics.dto.request.TrackEventsRequest;
import xyz.hustlytasker.analytics.dto.response.EventLogResponse;
import xyz.hustlytasker.analytics.dto.response.SessionTrendResponse;
import xyz.hustlytasker.analytics.entity.AnalyticsSession;
import xyz.hustlytasker.analytics.entity.Event;
import xyz.hustlytasker.analytics.repository.AnalyticsSessionRepository;
import xyz.hustlytasker.analytics.repository.EventRepository;
import xyz.hustlytasker.analytics.repository.EventTypeAtProjection;
import xyz.hustlytasker.analytics.service.TrackingService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * P4 Giai đoạn F — {@code trackEvent} (dạng lô) + {@code getSessionTrends} /
 * {@code getRecentEventLogs} / {@code getFrictionData}.
 *
 * <h2>Mọi cửa sổ thời gian đọc bean {@code Clock}</h2>
 * Ràng buộc thường trực ({@code D8}): cửa sổ 24 giờ và 7 ngày ở đây không test được nếu chúng gọi
 * {@code LocalDateTime.now()} trần.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrackingServiceImpl implements TrackingService {

    /**
     * {@code F5} — cửa sổ của biểu đồ phiên, hệ cũ: {@code now - 24 * 60 * 60 * 1000}, rồi dựng đúng
     * 24 ô một giờ.
     */
    static final int TREND_WINDOW_HOURS = 24;

    /** {@code F5} — cửa sổ của bản đồ nhiệt, hệ cũ: {@code now - 7 * 24 * 60 * 60 * 1000}. */
    static final int FRICTION_WINDOW_DAYS = 7;

    /** Hệ cũ: {@code getRecentEventLogs(limit = 20)}; giao diện gọi với 50. */
    static final int EVENT_LOG_DEFAULT_LIMIT = 20;

    /**
     * Trần của {@code limit}. Hệ cũ <b>không có</b> — {@code take: limit} nhận thẳng số client gửi,
     * nên một lượt {@code getRecentEventLogs(1_000_000)} là hợp lệ. Đây là khác biệt cố ý: một tham
     * số phân trang không có trần là một endpoint đọc không có trần.
     */
    static final int EVENT_LOG_MAX_LIMIT = 200;

    /**
     * Trần kích thước {@code metadata} sau khi tuần tự hoá, tính bằng ký tự.
     *
     * <p>Cột là {@code jsonb} không giới hạn, và đây là dữ liệu <b>client khai tự do</b> — không có
     * trần thì một request hợp lệ ghi được vài megabyte mỗi sự kiện, 50 sự kiện một lô. 4 KB rộng
     * hơn nhiều lần mọi payload đo lường thật (hệ cũ chưa từng ghi lấy một khoá).
     */
    static final int METADATA_MAX_CHARS = 4096;

    private final EventRepository eventRepository;
    private final AnalyticsSessionRepository analyticsSessionRepository;
    private final AnalyticsCallerGuard callerGuard;
    private final RateLimitService rateLimitService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * {@code F1} + {@code F4}.
     *
     * <h2>Thứ tự bốn bước không được đảo</h2>
     * <ol>
     *   <li><b>Rate limit trước</b>, và đếm theo <b>số sự kiện</b> chứ không theo số request
     *       ({@code F4}) — 50 sự kiện một lô biến một trần "60 request/phút" thành 3000 hàng/phút.</li>
     *   <li><b>Kiểm phiên tồn tại</b> — {@code Event.sessionId} là FK {@code NOT NULL}; để DB ném
     *       ràng buộc khoá ngoại sẽ cho client một lỗi 500 không đọc được.</li>
     *   <li><b>Kiểm chủ sở hữu phiên</b> ({@code P4-27}) — đây là chỗ thứ hai một khoá do client cấp
     *       chảy vào hệ thống, và là chỗ nguy hiểm hơn chỗ thứ nhất: gắn sự kiện của mình vào phiên
     *       người khác làm hỏng chính dữ liệu mà cụm này tồn tại để phân tích.</li>
     *   <li><b>Ghi cả lô một lần</b> ({@code saveAll}) — hệ cũ {@code createMany}.</li>
     * </ol>
     *
     * <h2>KHÔNG nuốt lỗi DB, và đó là khác biệt có chủ đích với {@code D5}</h2>
     * Hệ cũ {@code catch (error) { console.error(...) }} rồi <b>mất cả lô</b> trong im lặng.
     * {@code D5} chấp nhận việc mất dữ liệu đo lường là không nghiêm trọng, nhưng thứ không port là
     * <b>sự im lặng</b>. Ở đây bản port đi xa hơn một bước và để lỗi nổi lên thành lỗi thật: client
     * là bên duy nhất còn giữ lô sự kiện đó (nó tự gom, {@code Q-P4-3} = (a)), nên trả lỗi cho nó là
     * cách duy nhất để lô còn có cơ hội được gửi lại. Nuốt lỗi ở server là bảo đảm mất.
     */
    @Override
    @Transactional
    public int trackEvents(String userId, TrackEventsRequest request) {
        List<TrackEventItem> items = request.getEvents();
        if (!rateLimitService.isEventTrackingAllowed(userId, items.size())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        AnalyticsSession session = analyticsSessionRepository.findById(request.getTrackingSessionId())
                .orElseThrow(() -> new AppException(ErrorCode.ANALYTICS_SESSION_NOT_FOUND));
        if (!userId.equals(session.getUserId())) {
            throw new AppException(ErrorCode.ANALYTICS_SESSION_OWNER_MISMATCH);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        List<Event> rows = new ArrayList<>(items.size());
        for (TrackEventItem item : items) {
            rows.add(Event.builder()
                    .sessionId(session.getId())
                    .userId(userId)
                    .eventType(item.getEventType().trim())
                    .featureName(item.getFeatureName().trim())
                    .metadata(serializeMetadata(item.getMetadata()))
                    .createdAt(now)
                    .build());
        }
        eventRepository.saveAll(rows);
        return rows.size();
    }

    /**
     * {@code null} hoặc map rỗng ⇒ SQL {@code NULL}, <b>không bao giờ</b> JSON scalar {@code null}
     * ({@code P4-29}: 100% hàng hiện có trên Neon mang scalar {@code null}, và đó là thứ làm
     * {@code jsonb_object_keys} ném lỗi khi ai đó đi thống kê khoá).
     */
    private String serializeMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        String json;
        try {
            // ⚠️ Jackson 3 (tools.jackson.databind), KHÔNG phải com.fasterxml.jackson — cả hai jar
            // cùng có mặt trên classpath và chỉ bản Jackson 3 có bean trong context. Chọn nhầm cho
            // một lỗi lúc KHỞI ĐỘNG, không phải lúc biên dịch.
            json = objectMapper.writeValueAsString(metadata);
        } catch (RuntimeException e) {
            // Jackson 3 ném lỗi không kiểm tra. Với một Map đã qua bind thì gần như không xảy ra —
            // nhưng một giá trị lồng nhau tự tham chiếu thì có. Từ chối cả lô thay vì ghi cột hỏng.
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        if (json.length() > METADATA_MAX_CHARS) {
            throw new AppException(ErrorCode.EVENT_METADATA_TOO_LARGE);
        }
        return json;
    }

    /**
     * {@code F5} — {@code getSessionTrends}.
     *
     * <h2>24 ô được dựng SẴN rồi mới cộng, không phải gom từ dữ liệu có</h2>
     * Hệ cũ khởi tạo đủ 24 khoá {@code "HH:00"} bằng 0 rồi mới đếm. Giữ nguyên vì đó là thứ làm biểu
     * đồ có trục hoành liên tục: gom theo dữ liệu sẽ làm một giờ không có phiên nào <b>biến mất khỏi
     * trục</b> thay vì hiện thành một cột 0.
     *
     * <p>Gom ở tầng ứng dụng chứ không {@code GROUP BY} trong SQL — xem javadoc
     * {@code AnalyticsSessionRepository.findStartTimesByProfileIdSince}: {@code date_trunc} gom theo
     * múi giờ của DB, còn nhãn phải theo giờ của tiến trình.
     *
     * <p>⚠️ Một chi tiết của hệ cũ được giữ nguyên vì nó quan sát được: cột đầu tiên là giờ của
     * <b>24 giờ trước</b>, không phải 00:00. Trục hoành vì thế xoay theo thời điểm gọi.
     */
    @Override
    @Transactional(readOnly = true)
    public List<SessionTrendResponse> getSessionTrends(String callerUserId, String activeProfileId) {
        if (isBlocked(callerUserId, activeProfileId)) {
            return List.of();
        }

        LocalDateTime since = LocalDateTime.now(clock).minusHours(TREND_WINDOW_HOURS);
        Map<String, Integer> hourly = new LinkedHashMap<>();
        for (int i = 0; i < TREND_WINDOW_HOURS; i++) {
            hourly.put(hourLabel(since.plusHours(i)), 0);
        }

        for (LocalDateTime startTime
                : analyticsSessionRepository.findStartTimesByProfileIdSince(activeProfileId, since)) {
            // computeIfPresent: một phiên bắt đầu ĐÚNG mốc 24 giờ trước có thể rơi ra ngoài 24 nhãn
            // sau khi làm tròn giờ. Hệ cũ bỏ qua nó (`if (hourlyData[hour] !== undefined)`), và bỏ
            // qua là đúng — thêm một ô thứ 25 sẽ làm biểu đồ đổi hình dạng theo phút gọi.
            hourly.computeIfPresent(hourLabel(startTime), (k, v) -> v + 1);
        }

        return hourly.entrySet().stream()
                .map(e -> SessionTrendResponse.builder().time(e.getKey()).sessions(e.getValue()).build())
                .toList();
    }

    private String hourLabel(LocalDateTime at) {
        return String.format("%02d:00", at.getHour());
    }

    /** {@code F5} — {@code getRecentEventLogs}. */
    @Override
    @Transactional(readOnly = true)
    public List<EventLogResponse> getRecentEventLogs(String callerUserId, String activeProfileId, int limit) {
        if (isBlocked(callerUserId, activeProfileId)) {
            return List.of();
        }

        int effective = limit <= 0 ? EVENT_LOG_DEFAULT_LIMIT : Math.min(limit, EVENT_LOG_MAX_LIMIT);
        return eventRepository.findRecentByProfileId(activeProfileId, PageRequest.of(0, effective))
                .stream()
                .map(EventLogResponse::fromProjection)
                .toList();
    }

    /**
     * {@code F5} — {@code getFrictionData}.
     *
     * <h2>Trọng số và thứ tự hàng lấy nguyên văn hệ cũ</h2>
     * {@code REVISION} = 5, {@code ERROR} = 10, còn lại = 1. Hàng 0 là <b>Chủ nhật</b> vì
     * {@code Date.getDay()} của JS đánh số như vậy, và giao diện hệ cũ tự xoay lại thành Thứ Hai đầu
     * tuần ({@code FrictionHeatmap.tsx}: {@code [data[1], …, data[6], data[0]]}). Bản port <b>không
     * xoay hộ</b>: xoay ở server sẽ làm client hiện có xoay hai lần. Đây là hợp đồng, và javadoc của
     * {@code TrackingService} nói rõ.
     */
    @Override
    @Transactional(readOnly = true)
    public List<List<Integer>> getFrictionData(String callerUserId, String activeProfileId) {
        if (isBlocked(callerUserId, activeProfileId)) {
            return List.of();
        }

        LocalDateTime since = LocalDateTime.now(clock).minusDays(FRICTION_WINDOW_DAYS);
        int[][] matrix = new int[7][24];
        for (EventTypeAtProjection e : eventRepository.findTypesByProfileIdSince(activeProfileId, since)) {
            // DayOfWeek của Java: MONDAY=1 … SUNDAY=7. Date.getDay() của JS: SUNDAY=0 … SATURDAY=6.
            // `% 7` đưa SUNDAY(7) về 0 và giữ nguyên phần còn lại — đúng chỉ số hệ cũ dùng.
            int day = e.getCreatedAt().getDayOfWeek().getValue() % 7;
            matrix[day][e.getCreatedAt().getHour()] += weightOf(e.getEventType());
        }

        List<List<Integer>> result = new ArrayList<>(7);
        for (int[] row : matrix) {
            List<Integer> hours = new ArrayList<>(24);
            for (int count : row) {
                hours.add(count);
            }
            result.add(hours);
        }
        return result;
    }

    private int weightOf(String eventType) {
        if ("REVISION".equals(eventType)) {
            return 5;
        }
        if ("ERROR".equals(eventType)) {
            return 10;
        }
        return 1;
    }

    /**
     * Hai cổng trả mảng RỖNG của cả ba đường đọc (msg#25–26 + {@code AUDIT HT-034}).
     *
     * <p>Thứ tự bắt buộc: kiểm {@code activeProfileId} <b>trước</b>, vì
     * {@link AnalyticsCallerGuard#callerIsClient} tra {@code ProfileAccess} theo đúng id đó — gọi nó
     * với {@code null} là một lượt đọc DB vô nghĩa.
     */
    private boolean isBlocked(String callerUserId, String activeProfileId) {
        return activeProfileId == null
                || activeProfileId.isBlank()
                || callerGuard.callerIsClient(callerUserId, activeProfileId);
    }
}
