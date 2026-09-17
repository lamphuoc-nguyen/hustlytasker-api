package xyz.hustlytasker.availability.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.availability.dto.response.AvailabilityWeekResponse;
import xyz.hustlytasker.availability.dto.response.DailyAvailabilityResponse;
import xyz.hustlytasker.availability.dto.response.ScheduleExceptionResponse;
import xyz.hustlytasker.availability.dto.response.ScheduleRuleResponse;
import xyz.hustlytasker.availability.entity.DailyAvailability;
import xyz.hustlytasker.availability.entity.ScheduleException;
import xyz.hustlytasker.availability.entity.ScheduleRule;
import xyz.hustlytasker.availability.repository.DailyAvailabilityRepository;
import xyz.hustlytasker.availability.repository.ScheduleExceptionRepository;
import xyz.hustlytasker.availability.repository.ScheduleRuleRepository;
import xyz.hustlytasker.availability.service.AvailabilityService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AvailabilityServiceImpl implements AvailabilityService, xyz.hustlytasker.availability.service.AvailabilityCheckerService {

    private final ScheduleRuleRepository scheduleRuleRepository;
    private final ScheduleExceptionRepository scheduleExceptionRepository;
    private final DailyAvailabilityRepository dailyAvailabilityRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final java.time.Clock clock;
    private final EntitlementsService entitlementsService;

    @Override
    @Transactional(readOnly = true)
    public AvailabilityWeekResponse getMyAvailabilityWeek(String workspaceId, String userId, LocalDateTime start, LocalDateTime end) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);

        List<ScheduleRule> rules = scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId);
        List<ScheduleException> exceptions = scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, start, end);
        List<DailyAvailability> dailyRecords = dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, start, end);

        return new AvailabilityWeekResponse(
            rules.stream().map(this::mapRule).collect(Collectors.toList()),
            exceptions.stream().map(this::mapException).collect(Collectors.toList()),
            dailyRecords.stream().map(this::mapDaily).collect(Collectors.toList())
        );
    }

    @Override
    @Transactional(readOnly = true)
    public AvailabilityWeekResponse getAdminAvailabilityWeek(String workspaceId, String userId, LocalDateTime start, LocalDateTime end) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);

        List<ScheduleRule> rules = scheduleRuleRepository.findByWorkspaceId(workspaceId);
        List<ScheduleException> exceptions = scheduleExceptionRepository.findByWorkspaceIdAndDateBetween(workspaceId, start, end);
        List<DailyAvailability> dailyRecords = dailyAvailabilityRepository.findByWorkspaceIdAndDateBetween(workspaceId, start, end);

        return new AvailabilityWeekResponse(
            rules.stream().map(this::mapRule).collect(Collectors.toList()),
            exceptions.stream().map(this::mapException).collect(Collectors.toList()),
            dailyRecords.stream().map(this::mapDaily).collect(Collectors.toList())
        );
    }

    /**
     * ⚠️ {@code profileId} PHẢI lấy từ {@code Workspace.profileId}, không phải từ {@code userId}.
     *
     * <p>Cả ba đường ghi của P1 từng đặt {@code setProfileId(userId) // fallback}. Cột đó có FK
     * {@code ON DELETE RESTRICT} sang {@code Profile(id)}, nên **mọi lệnh ghi đều ném vi phạm khoá
     * ngoại trên database thật** — tức toàn bộ nửa "ghi" của P1 chưa từng chạy được. Không test nào
     * đỏ vì lượt đầu không có test nào đi qua đường ghi.
     *
     * <p>Một workspace thuộc đúng một profile, nên đây là quan hệ suy được chứ không phải một tham
     * số mới cần client gửi lên. Cùng khuôn {@code TaskServiceImpl} đã dùng cho {@code Task}
     * (:146/:281): nạp workspace rồi đọc {@code workspace.getProfileId()}.
     */
    private String profileIdOf(String workspaceId) {
        return workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .getProfileId();
    }

    @Override
    @Transactional
    public void saveMyDailyAvailability(String workspaceId, String userId, xyz.hustlytasker.availability.dto.request.SaveDailyAvailabilityRequest request) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        assertWriteAllowedFor(workspaceId);

        // Trước đây ném `IllegalArgumentException` ⇒ không có handler ⇒ **500**. Đây là một lời từ
        // chối nghiệp vụ bình thường, client sửa được, nên nó phải là 400 có mã.
        if (request.date().isBefore(LocalDateTime.now(clock).toLocalDate().atStartOfDay())) {
            throw new AppException(ErrorCode.SCHEDULE_PAST_DATE_IMMUTABLE);
        }

        // Normalize schedule24slot values to allowed ones
        java.util.Map<String, String> normalized = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, String> entry : request.schedule24slot().entrySet()) {
            String val = entry.getValue();
            if (!List.of("EMPTY", "FREE", "BUSY", "TENTATIVE").contains(val)) {
                val = "EMPTY";
            }
            normalized.put(entry.getKey(), val);
        }

        String profileId = profileIdOf(workspaceId);
        DailyAvailability da = dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDate(workspaceId, userId, request.date())
            .orElseGet(() -> {
                DailyAvailability newDa = new DailyAvailability();
                newDa.setId(java.util.UUID.randomUUID().toString());
                newDa.setWorkspaceId(workspaceId);
                newDa.setUserId(userId);
                newDa.setProfileId(profileId);
                newDa.setDate(request.date());
                newDa.setCreatedAt(LocalDateTime.now(clock));
                return newDa;
            });

        da.setSchedule24slot(normalized);
        da.setUpdatedAt(LocalDateTime.now(clock));
        dailyAvailabilityRepository.save(da);
    }

    /**
     * ⚠️ Đây là <b>upsert</b> thật, không phải insert. Lượt P1 đầu tiên luôn
     * {@code new ScheduleRule()} + UUID mới, nên mỗi lượt "sửa" từ UI đẻ thêm một dòng — và
     * {@code getMyAvailabilityWeek} trả về cả đống bản sao của cùng một thứ Hai.
     *
     * <p>Khoá tự nhiên {@code (workspaceId, userId, dayOfWeek)} <b>không phải do tầng này nghĩ
     * ra</b>: baseline đã có UNIQUE {@code (userId, dayOfWeek, workspaceId, profileId)}
     * ({@code V1__baseline.sql:3238}). Tức bản cũ không chỉ sai về ngữ nghĩa mà còn <b>chạy thẳng
     * vào một ràng buộc UNIQUE</b> ở lượt lưu thứ hai cho cùng một ngày trong tuần.
     *
     * <p>Ngữ nghĩa này cũng đúng với động từ HTTP mà controller đang dùng: {@code PUT .../rules}
     * phải idempotent — gọi hai lần với cùng thân request cho ra cùng một trạng thái.
     */
    @Override
    @Transactional
    public void upsertScheduleRule(String workspaceId, String userId, xyz.hustlytasker.availability.dto.request.UpsertScheduleRuleRequest request) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        assertWriteAllowedFor(workspaceId);
        requireValidTime(request.startTime());
        requireValidTime(request.endTime());
        requireValidZone(request.timezone());

        ScheduleRule rule = scheduleRuleRepository
                .findByWorkspaceIdAndUserIdAndDayOfWeek(workspaceId, userId, request.dayOfWeek())
                .orElseGet(() -> {
                    ScheduleRule fresh = new ScheduleRule();
                    fresh.setId(java.util.UUID.randomUUID().toString());
                    fresh.setWorkspaceId(workspaceId);
                    fresh.setUserId(userId);
                    fresh.setProfileId(profileIdOf(workspaceId));
                    fresh.setDayOfWeek(request.dayOfWeek());
                    fresh.setCreatedAt(LocalDateTime.now(clock));
                    return fresh;
                });

        rule.setStartTime(request.startTime());
        rule.setEndTime(request.endTime());
        rule.setTimezone(request.timezone());
        rule.setIsActive(request.isActive());
        rule.setUpdatedById(userId);
        rule.setUpdatedAt(LocalDateTime.now(clock));
        scheduleRuleRepository.save(rule);
    }

    @Override
    @Transactional
    public void createBatchScheduleExceptions(String workspaceId, String userId, List<xyz.hustlytasker.availability.dto.request.BatchScheduleExceptionRequest> requests) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        assertWriteAllowedFor(workspaceId);

        // OC A6: kiểm CẢ lô trước khi ghi dòng nào — một phần tử hỏng thì không lưu nửa lô.
        for (var req : requests) {
            requireValidTime(req.startTime());
            requireValidTime(req.endTime());
        }

        // Một lượt nạp cho cả lô, không phải mỗi phần tử một lượt.
        String profileId = profileIdOf(workspaceId);
        for (var req : requests) {
            ScheduleException ex = new ScheduleException();
            ex.setId(java.util.UUID.randomUUID().toString());
            ex.setWorkspaceId(workspaceId);
            ex.setUserId(userId);
            ex.setProfileId(profileId);
            ex.setDate(req.date());
            ex.setStartTime(req.startTime());
            ex.setEndTime(req.endTime());
            ex.setType(req.type());
            ex.setReason(req.reason());
            ex.setUpdatedById(userId);
            ex.setCreatedAt(LocalDateTime.now(clock));
            ex.setUpdatedAt(LocalDateTime.now(clock));
            scheduleExceptionRepository.save(ex);
        }
    }

    /**
     * ⚠️ {@code verifyAccess(..., MEMBER)} một mình là KHÔNG ĐỦ ở đây, và lượt P1 đầu tiên dừng
     * đúng ở chỗ đó: nó gọi {@code deleteById(ruleId)} trần kèm chú thích
     * {@code // Should ideally check ownership}. Hai lỗ, không phải một:
     * <ul>
     *   <li><b>Xuyên workspace</b> — kẻ gọi truyền {@code workspaceId} của chính mình (qua được
     *       {@code verifyAccess}) nhưng {@code ruleId} của workspace khác; {@code deleteById}
     *       không nhìn workspace nào cả.</li>
     *   <li><b>Trong CÙNG workspace</b> — thành viên xoá lịch của đồng nghiệp. Đây là vế mà
     *       {@code verifyAccess} <b>về bản chất</b> không thể thấy: nó trả lời "anh có ở trong
     *       workspace này không", không phải "dòng này có phải của anh không".</li>
     * </ul>
     * Cả hai đóng bằng cùng một cách: điều kiện xoá mang đủ ba cột, và tầng này đọc SỐ DÒNG trả về.
     *
     * <p>Không có đường nào cho ADMIN xoá lịch của người khác — cố ý, đúng Giai đoạn C của
     * checklist ("không ai sửa được lịch của người khác"). Cụm ADMIN hiện chỉ có quyền ĐỌC
     * ({@code getAdminAvailabilityWeek}). Mở quyền ghi cho ADMIN là một QUYẾT ĐỊNH mới, không phải
     * một tiện ích thêm vào.
     */
    @Override
    @Transactional
    public void deleteScheduleRule(String workspaceId, String userId, String ruleId) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        assertWriteAllowedFor(workspaceId);
        if (scheduleRuleRepository.deleteByIdAndWorkspaceIdAndUserId(ruleId, workspaceId, userId) == 0) {
            throw new AppException(ErrorCode.SCHEDULE_RULE_NOT_FOUND);
        }
    }

    /** Cùng hai lỗ và cùng cách đóng như {@link #deleteScheduleRule} — xem javadoc ở đó. */
    @Override
    @Transactional
    public void deleteScheduleException(String workspaceId, String userId, String exceptionId) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        assertWriteAllowedFor(workspaceId);
        if (scheduleExceptionRepository.deleteByIdAndWorkspaceIdAndUserId(exceptionId, workspaceId, userId) == 0) {
            throw new AppException(ErrorCode.SCHEDULE_EXCEPTION_NOT_FOUND);
        }
    }

    /**
     * ⚠️ Luật ở đây do chủ dự án chốt 2026-09-08 (xem {@code PROMPT_P_REMAINING.md} MỤC 1), không
     * phải suy diễn từ code cũ:
     * <ul>
     *   <li>{@code BLOCK}/{@code ADD} chỉ ăn đúng khung giờ {@code startTime}-{@code endTime} của
     *       nó, không phải cả ngày — và nó THẮNG {@code ScheduleRule} cho đúng khung giờ đó.</li>
     *   <li>{@code ScheduleRule} là giờ làm việc: có rule đang {@code isActive} cho đúng thứ trong
     *       tuần và giờ hỏi nằm trong {@code [startTime, endTime]} thì mới rảnh; ĐÃ CÓ rule cho
     *       ngày đó nhưng nằm ngoài khung giờ, hoặc rule đang tắt, thì bận cả ngày đó. Nhưng nếu
     *       người dùng CHƯA cấu hình rule nào ({@code rules} rỗng) thì coi như rảnh, để không khoá
     *       đường giao việc trước khi ai đó chạm vào màn hình lịch.</li>
     *   <li>Ô {@code BUSY} thủ công trong {@code DailyAvailability} luôn thắng cuối cùng (chỉ có
     *       chiều thu hẹp — biến rảnh thành bận — không có chiều ngược lại).</li>
     *   <li>{@code timezone} của từng rule/exception được tôn trọng: quy đổi thời điểm hỏi
     *       ({@code time}, đọc theo múi giờ của bean {@code Clock}) sang múi giờ RIÊNG của từng
     *       dòng trước khi so ngày-trong-tuần và giờ, vì hai dòng có thể ở hai múi giờ khác nhau.</li>
     * </ul>
     */
    /**
     * AF A2.3 (OPEN_ITEMS N44 (3)): năm đường ghi lịch rảnh/bận chưa qua khoá ghi theo gói (GRACE chỉ-đọc / LOCKED). Xoá
     * rule/exception cũng là SỬA lịch, không phải "giải phóng tài nguyên" như removeMember, nên gate cả năm. Đứng SAU verifyAccess.
     */
    private void assertWriteAllowedFor(String workspaceId) {
        String profileId = workspaceRepository.findById(workspaceId)
                .map(xyz.hustlytasker.tenant.entity.Workspace::getProfileId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        entitlementsService.assertWriteAllowed(profileId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isAvailable(String workspaceId, String userId, LocalDateTime time) {
        java.time.Instant queriedInstant = time.atZone(clock.getZone()).toInstant();

        // Nới rộng ±1 ngày vì quy đổi múi giờ có thể đẩy "ngày" của một dòng sang hôm trước/sau so
        // với ngày của `time` trong múi giờ của Clock.
        List<ScheduleException> exceptions = scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(
            workspaceId, userId,
            time.toLocalDate().minusDays(1).atStartOfDay(),
            time.toLocalDate().plusDays(1).atTime(23, 59, 59));

        Boolean exceptionVerdict = null;
        for (ScheduleException ex : exceptions) {
            // OC A6: dòng hỏng (lưu trước khi có validate lúc ghi) bị bỏ qua thay vì làm 500 cả đường giao việc.
            boolean inWindow;
            try {
                java.time.ZonedDateTime inExceptionZone = queriedInstant.atZone(java.time.ZoneId.of(ex.getTimezone()));
                inWindow = inExceptionZone.toLocalDate().equals(ex.getDate().toLocalDate())
                        && isWithinWindow(inExceptionZone.toLocalTime(), ex.getStartTime(), ex.getEndTime());
            } catch (java.time.DateTimeException e) {
                log.warn("availability: bỏ qua ScheduleException {} hỏng (timezone={} {}-{}): {}",
                        ex.getId(), ex.getTimezone(), ex.getStartTime(), ex.getEndTime(), e.getMessage());
                continue;
            }
            if (!inWindow) {
                continue;
            }
            if (ex.getType() == xyz.hustlytasker.availability.entity.ScheduleExceptionType.BLOCK) {
                // BLOCK thắng ADD nếu cả hai vô tình chồng khung giờ — dè dặt về phía không giao việc.
                exceptionVerdict = Boolean.FALSE;
                break;
            }
            exceptionVerdict = Boolean.TRUE;
        }

        boolean available = exceptionVerdict != null ? exceptionVerdict : matchesActiveRuleWindow(workspaceId, userId, queriedInstant);

        if (available) {
            boolean busyInDailySlot = dailyAvailabilityRepository
                .findByWorkspaceIdAndUserIdAndDate(workspaceId, userId, time.toLocalDate().atStartOfDay())
                .map(da -> "BUSY".equals(da.getSchedule24slot().getOrDefault(String.valueOf(time.getHour()), "EMPTY")))
                .orElse(false);
            if (busyInDailySlot) {
                available = false;
            }
        }

        return available;
    }

    private boolean matchesActiveRuleWindow(String workspaceId, String userId, java.time.Instant queriedInstant) {
        List<ScheduleRule> rules = scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId);
        if (rules.isEmpty()) {
            return true;
        }
        for (ScheduleRule rule : rules) {
            if (!Boolean.TRUE.equals(rule.getIsActive())) {
                continue;
            }
            try {
                java.time.ZonedDateTime inRuleZone = queriedInstant.atZone(java.time.ZoneId.of(rule.getTimezone()));
                if (inRuleZone.getDayOfWeek().getValue() != rule.getDayOfWeek()) {
                    continue;
                }
                if (isWithinWindow(inRuleZone.toLocalTime(), rule.getStartTime(), rule.getEndTime())) {
                    return true;
                }
            } catch (java.time.DateTimeException e) {
                // OC A6: rule hỏng không làm rảnh cũng không làm 500 — các rule còn lại quyết định.
                log.warn("availability: bỏ qua ScheduleRule {} hỏng (timezone={} {}-{}): {}",
                        rule.getId(), rule.getTimezone(), rule.getStartTime(), rule.getEndTime(), e.getMessage());
            }
        }
        return false;
    }

    private static void requireValidTime(String value) {
        try {
            java.time.LocalTime.parse(value);
        } catch (java.time.DateTimeException | NullPointerException e) {
            throw new AppException(ErrorCode.SCHEDULE_TIME_INVALID);
        }
    }

    private static void requireValidZone(String value) {
        try {
            java.time.ZoneId.of(value);
        } catch (java.time.DateTimeException | NullPointerException e) {
            throw new AppException(ErrorCode.SCHEDULE_TIME_INVALID);
        }
    }

    private boolean isWithinWindow(java.time.LocalTime time, String startTime, String endTime) {
        java.time.LocalTime start = java.time.LocalTime.parse(startTime);
        java.time.LocalTime end = java.time.LocalTime.parse(endTime);
        return !time.isBefore(start) && time.isBefore(end);
    }

    private ScheduleRuleResponse mapRule(ScheduleRule rule) {
        return new ScheduleRuleResponse(
            rule.getId(), rule.getUserId(), rule.getDayOfWeek(), rule.getStartTime(),
            rule.getEndTime(), rule.getTimezone(), rule.getIsActive()
        );
    }

    private ScheduleExceptionResponse mapException(ScheduleException ex) {
        return new ScheduleExceptionResponse(
            ex.getId(), ex.getUserId(), ex.getDate(), ex.getStartTime(),
            ex.getEndTime(), ex.getType(), ex.getReason()
        );
    }

    private DailyAvailabilityResponse mapDaily(DailyAvailability da) {
        return new DailyAvailabilityResponse(
            da.getId(), da.getUserId(), da.getDate(), da.getSchedule24slot()
        );
    }
}
