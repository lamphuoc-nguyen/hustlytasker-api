package xyz.hustlytasker.availability.service.impl;

import lombok.RequiredArgsConstructor;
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

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AvailabilityServiceImpl implements AvailabilityService, xyz.hustlytasker.availability.service.AvailabilityCheckerService {

    private final ScheduleRuleRepository scheduleRuleRepository;
    private final ScheduleExceptionRepository scheduleExceptionRepository;
    private final DailyAvailabilityRepository dailyAvailabilityRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final java.time.Clock clock;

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

        ScheduleRule rule = scheduleRuleRepository
                .findByWorkspaceIdAndUserIdAndDayOfWeek(workspaceId, userId, request.dayOfWeek())
                .orElseGet(() -> {
                    ScheduleRule fresh = new ScheduleRule();
                    fresh.setId(java.util.UUID.randomUUID().toString());
                    fresh.setWorkspaceId(workspaceId);
                    fresh.setUserId(userId);
                    fresh.setProfileId(profileIdOf(workspaceId));
                    fresh.setDayOfWeek(request.dayOfWeek());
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
        if (scheduleRuleRepository.deleteByIdAndWorkspaceIdAndUserId(ruleId, workspaceId, userId) == 0) {
            throw new AppException(ErrorCode.SCHEDULE_RULE_NOT_FOUND);
        }
    }

    /** Cùng hai lỗ và cùng cách đóng như {@link #deleteScheduleRule} — xem javadoc ở đó. */
    @Override
    @Transactional
    public void deleteScheduleException(String workspaceId, String userId, String exceptionId) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        if (scheduleExceptionRepository.deleteByIdAndWorkspaceIdAndUserId(exceptionId, workspaceId, userId) == 0) {
            throw new AppException(ErrorCode.SCHEDULE_EXCEPTION_NOT_FOUND);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isAvailable(String workspaceId, String userId, LocalDateTime time) {
        // Find if there are BLOCK exceptions
        List<ScheduleException> exceptions = scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(
            workspaceId, userId, time.toLocalDate().atStartOfDay(), time.toLocalDate().atTime(23, 59, 59));
        
        for (ScheduleException ex : exceptions) {
            if (ex.getType() == xyz.hustlytasker.availability.entity.ScheduleExceptionType.BLOCK) {
                // Simplified: if there's any block on that day, or we can check exact time
                return false; 
            }
        }

        // Check DailyAvailability
        return dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDate(workspaceId, userId, time.toLocalDate().atStartOfDay())
            .map(da -> {
                String hourKey = String.valueOf(time.getHour());
                String status = da.getSchedule24slot().getOrDefault(hourKey, "EMPTY");
                return !"BUSY".equals(status);
            })
            .orElse(true);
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
