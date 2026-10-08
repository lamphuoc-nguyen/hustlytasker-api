package xyz.hustlytasker.availability.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import xyz.hustlytasker.availability.dto.response.AvailabilityWeekResponse;
import xyz.hustlytasker.availability.entity.DailyAvailability;
import xyz.hustlytasker.availability.entity.ScheduleException;
import xyz.hustlytasker.availability.entity.ScheduleExceptionType;
import xyz.hustlytasker.availability.entity.ScheduleRule;
import xyz.hustlytasker.availability.repository.DailyAvailabilityRepository;
import xyz.hustlytasker.availability.repository.ScheduleExceptionRepository;
import xyz.hustlytasker.availability.repository.ScheduleRuleRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AvailabilityServiceImplTest {

    @Mock
    private EntitlementsService entitlementsService; // AF A2.3: khoá ghi theo gói trên năm đường ghi lịch

    @Mock
    private ScheduleRuleRepository scheduleRuleRepository;
    @Mock
    private ScheduleExceptionRepository scheduleExceptionRepository;
    @Mock
    private DailyAvailabilityRepository dailyAvailabilityRepository;
    @Mock
    private WorkspaceAccessService workspaceAccessService;
    @Mock
    private java.time.Clock clock;

    @InjectMocks
    private AvailabilityServiceImpl availabilityService;

    private final String workspaceId = "ws1";
    private final String userId = "user1";
    private final LocalDateTime start = LocalDateTime.now();
    private final LocalDateTime end = LocalDateTime.now().plusDays(7);

    @BeforeEach
    void setUp() {
        // lenient: hai test getMyAvailabilityWeek/getAdminAvailabilityWeek không chạm isAvailable
        // nên không gọi clock.getZone() — strict stub sẽ đánh dấu "unnecessary" nếu không nới.
        org.mockito.Mockito.lenient().when(clock.getZone()).thenReturn(ZoneId.of("Asia/Ho_Chi_Minh"));
    }

    @Test
    void getMyAvailabilityWeek_verifiesMemberAccessAndReturnsData() {
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(Collections.emptyList());
        when(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, start, end))
            .thenReturn(Collections.emptyList());
        when(dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, start, end))
            .thenReturn(Collections.emptyList());

        AvailabilityWeekResponse response = availabilityService.getMyAvailabilityWeek(workspaceId, userId, start, end);

        verify(workspaceAccessService).verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        assertNotNull(response);
    }

    @Test
    void getAdminAvailabilityWeek_verifiesAdminAccessAndReturnsData() {
        when(scheduleRuleRepository.findByWorkspaceId(workspaceId))
            .thenReturn(Collections.emptyList());
        when(scheduleExceptionRepository.findByWorkspaceIdAndDateBetween(workspaceId, start, end))
            .thenReturn(Collections.emptyList());
        when(dailyAvailabilityRepository.findByWorkspaceIdAndDateBetween(workspaceId, start, end))
            .thenReturn(Collections.emptyList());

        AvailabilityWeekResponse response = availabilityService.getAdminAvailabilityWeek(workspaceId, userId, start, end);

        verify(workspaceAccessService).verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);
        assertNotNull(response);
    }

    // --- isAvailable ---
    // Luật chốt với chủ dự án 2026-09-08 (PROMPT_P_REMAINING.md MỤC 1): BLOCK/ADD chỉ ăn đúng khung
    // giờ của nó (không phải cả ngày) và thắng ScheduleRule cho khung giờ đó; ScheduleRule là giờ
    // làm việc (không có rule nào ⇒ coi như rảnh, có rule mà ngoài giờ/rule tắt ⇒ bận); ô BUSY thủ
    // công trong DailyAvailability luôn thắng cuối; mỗi dòng được so theo ĐÚNG timezone của nó.

    private final LocalDateTime queryTime = LocalDateTime.of(2026, 9, 8, 15, 0);
    private final LocalDateTime dayStart = queryTime.toLocalDate().atStartOfDay();
    private final LocalDateTime rangeStart = queryTime.toLocalDate().minusDays(1).atStartOfDay();
    private final LocalDateTime rangeEnd = queryTime.toLocalDate().plusDays(1).atTime(23, 59, 59);
    private final int dayOfWeek = queryTime.getDayOfWeek().getValue();

    private ScheduleException exception(ScheduleExceptionType type, String startTime, String endTime) {
        return exception(type, startTime, endTime, "Asia/Ho_Chi_Minh", dayStart);
    }

    private ScheduleException exception(ScheduleExceptionType type, String startTime, String endTime, String timezone, LocalDateTime date) {
        ScheduleException ex = new ScheduleException();
        ex.setId("ex1");
        ex.setWorkspaceId(workspaceId);
        ex.setUserId(userId);
        ex.setDate(date);
        ex.setStartTime(startTime);
        ex.setEndTime(endTime);
        ex.setType(type);
        ex.setTimezone(timezone);
        return ex;
    }

    private ScheduleRule rule(int dayOfWeek, boolean active, String startTime, String endTime) {
        ScheduleRule rule = new ScheduleRule();
        rule.setId("rule1");
        rule.setWorkspaceId(workspaceId);
        rule.setUserId(userId);
        rule.setDayOfWeek(dayOfWeek);
        rule.setStartTime(startTime);
        rule.setEndTime(endTime);
        rule.setTimezone("Asia/Ho_Chi_Minh");
        rule.setIsActive(active);
        return rule;
    }

    private DailyAvailability dailyAvailability(Map<String, String> schedule24slot) {
        DailyAvailability da = new DailyAvailability();
        da.setId("da1");
        da.setWorkspaceId(workspaceId);
        da.setUserId(userId);
        da.setDate(dayStart);
        da.setSchedule24slot(schedule24slot);
        return da;
    }

    private void stubNoExceptions() {
        when(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, rangeStart, rangeEnd))
            .thenReturn(Collections.emptyList());
    }

    private void stubNoDailyRecord() {
        when(dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDate(workspaceId, userId, dayStart))
            .thenReturn(java.util.Optional.empty());
    }

    @Test
    void isAvailable_noExceptionsNoRulesNoDailyRecord_returnsTrue() {
        stubNoExceptions();
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId)).thenReturn(Collections.emptyList());
        stubNoDailyRecord();

        assertTrue(availabilityService.isAvailable(workspaceId, userId, queryTime));
        // Chưa cấu hình lịch nào thì không được khoá đường giao việc — khác thẳng với hành vi cũ
        // (ScheduleRule trước đây không hề được đọc tới, không phải chỉ vì rỗng).
        verify(scheduleRuleRepository).findByWorkspaceIdAndUserId(workspaceId, userId);
    }

    @Test
    void isAvailable_blockExceptionCoveringQueriedTime_returnsFalse() {
        when(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, rangeStart, rangeEnd))
            .thenReturn(List.of(exception(ScheduleExceptionType.BLOCK, "14:00", "16:00")));

        assertFalse(availabilityService.isAvailable(workspaceId, userId, queryTime));
        // BLOCK thắng ngay ⇒ không cần đọc ScheduleRule hay DailyAvailability cho khung giờ này.
        verifyNoInteractions(scheduleRuleRepository, dailyAvailabilityRepository);
    }

    @Test
    void isAvailable_blockExceptionOutsideQueriedWindow_onlyBlocksItsOwnWindow_returnsTrue() {
        // Fix cho lỗi "cả ngày": block 09:00-10:00 không còn ăn giờ 15:00 đang hỏi.
        when(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, rangeStart, rangeEnd))
            .thenReturn(List.of(exception(ScheduleExceptionType.BLOCK, "09:00", "10:00")));
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId)).thenReturn(Collections.emptyList());
        stubNoDailyRecord();

        assertTrue(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    @Test
    void isAvailable_addExceptionCoveringQueriedTime_overridesRuleWithoutConsultingIt_returnsTrue() {
        when(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, rangeStart, rangeEnd))
            .thenReturn(List.of(exception(ScheduleExceptionType.ADD, "14:00", "16:00")));
        stubNoDailyRecord();

        assertTrue(availabilityService.isAvailable(workspaceId, userId, queryTime));
        verifyNoInteractions(scheduleRuleRepository);
    }

    @Test
    void isAvailable_ruleActiveAndQueriedTimeWithinWorkingHours_returnsTrue() {
        stubNoExceptions();
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(List.of(rule(dayOfWeek, true, "09:00", "18:00")));
        stubNoDailyRecord();

        assertTrue(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    @Test
    void isAvailable_ruleActiveButQueriedTimeOutsideWorkingHours_returnsFalse() {
        stubNoExceptions();
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(List.of(rule(dayOfWeek, true, "09:00", "12:00")));

        assertFalse(availabilityService.isAvailable(workspaceId, userId, queryTime));
        // available=false ⇒ không cần đọc DailyAvailability, giữ vòng đời truy vấn ngắn nhất có thể.
        verifyNoInteractions(dailyAvailabilityRepository);
    }

    @Test
    void isAvailable_ruleInactiveForThatDay_returnsFalse() {
        stubNoExceptions();
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(List.of(rule(dayOfWeek, false, "09:00", "18:00")));

        assertFalse(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    @Test
    void isAvailable_rulesConfiguredForOtherDaysOnly_thisDayDefaultsUnavailable() {
        int otherDay = dayOfWeek % 7 + 1;
        stubNoExceptions();
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(List.of(rule(otherDay, true, "00:00", "23:59")));

        assertFalse(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    @Test
    void isAvailable_dailyBusyOverridesActiveRuleWindow_returnsFalse() {
        stubNoExceptions();
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(List.of(rule(dayOfWeek, true, "09:00", "18:00")));
        when(dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDate(workspaceId, userId, dayStart))
            .thenReturn(java.util.Optional.of(dailyAvailability(Map.of("15", "BUSY"))));

        assertFalse(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    @Test
    void isAvailable_dailyTentativeDoesNotOverrideActiveRuleWindow_returnsTrue() {
        // TENTATIVE bị coi như rảnh — không có xử lý riêng cho trạng thái này (chốt với chủ dự án).
        stubNoExceptions();
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(List.of(rule(dayOfWeek, true, "09:00", "18:00")));
        when(dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDate(workspaceId, userId, dayStart))
            .thenReturn(java.util.Optional.of(dailyAvailability(Map.of("15", "TENTATIVE"))));

        assertTrue(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    @Test
    void isAvailable_dailyMissingHourKey_defaultsToAvailable() {
        stubNoExceptions();
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(List.of(rule(dayOfWeek, true, "09:00", "18:00")));
        when(dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDate(workspaceId, userId, dayStart))
            .thenReturn(java.util.Optional.of(dailyAvailability(Map.of("9", "BUSY"))));

        assertTrue(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    /**
     * OC A6 (OPEN_ITEMS N47-9): timezone/giờ rác đã lỡ nằm trong DB (upsert trước bản vá chỉ {@code @NotBlank}) làm
     * {@code ZoneId.of}/{@code LocalTime.parse} ném ⇒ giao task và VeloxHelper trả 500 cho cả workspace. Dòng hỏng bị bỏ
     * qua; các dòng lành vẫn quyết định như cũ.
     */
    @Test
    void isAvailable_aRuleWithAGarbageTimezoneIsSkipped_theHealthyRuleStillDecides() {
        stubNoExceptions();
        ScheduleRule broken = rule(dayOfWeek % 7 + 1, true, "09:00", "18:00");
        broken.setTimezone("xx");
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId))
            .thenReturn(List.of(broken, rule(dayOfWeek, true, "09:00", "18:00")));
        stubNoDailyRecord();

        assertTrue(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    @Test
    void isAvailable_anExceptionWithAGarbageTimeIsSkipped_insteadOfThrowing() {
        when(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, rangeStart, rangeEnd))
            .thenReturn(List.of(exception(ScheduleExceptionType.BLOCK, "9h", "25:99")));
        when(scheduleRuleRepository.findByWorkspaceIdAndUserId(workspaceId, userId)).thenReturn(Collections.emptyList());
        stubNoDailyRecord();

        assertTrue(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }

    @Test
    void isAvailable_blockInDifferentTimezone_convertsBeforeComparing_returnsFalse() {
        // Clock ở Asia/Ho_Chi_Minh (+7): 2026-09-08 15:00 HCM == 2026-09-08 08:00 UTC. Exception khai
        // 07:00-09:00 theo UTC — nếu so trần theo giờ HCM (15:00) sẽ KHÔNG khớp; so đúng theo
        // timezone riêng của dòng exception thì khớp. Đây là bằng chứng quy đổi timezone chạy đúng.
        when(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(workspaceId, userId, rangeStart, rangeEnd))
            .thenReturn(List.of(exception(ScheduleExceptionType.BLOCK, "07:00", "09:00", "UTC", dayStart)));

        assertFalse(availabilityService.isAvailable(workspaceId, userId, queryTime));
    }
}
