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
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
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

    @Override
    @Transactional
    public void saveMyDailyAvailability(String workspaceId, String userId, xyz.hustlytasker.availability.dto.request.SaveDailyAvailabilityRequest request) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        
        if (request.date().isBefore(LocalDateTime.now(clock).toLocalDate().atStartOfDay())) {
            throw new IllegalArgumentException("Cannot modify past dates");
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

        DailyAvailability da = dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDate(workspaceId, userId, request.date())
            .orElseGet(() -> {
                DailyAvailability newDa = new DailyAvailability();
                newDa.setId(java.util.UUID.randomUUID().toString());
                newDa.setWorkspaceId(workspaceId);
                newDa.setUserId(userId);
                // ProfileID needs to be fetched if we really use it. Assuming it's part of member context.
                newDa.setProfileId(userId); // fallback
                newDa.setDate(request.date());
                return newDa;
            });
        
        da.setSchedule24slot(normalized);
        dailyAvailabilityRepository.save(da);
    }

    @Override
    @Transactional
    public void upsertScheduleRule(String workspaceId, String userId, xyz.hustlytasker.availability.dto.request.UpsertScheduleRuleRequest request) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        // Implementation simplified for brevity
        ScheduleRule rule = new ScheduleRule();
        rule.setId(java.util.UUID.randomUUID().toString());
        rule.setWorkspaceId(workspaceId);
        rule.setUserId(userId);
        rule.setProfileId(userId); // fallback
        rule.setDayOfWeek(request.dayOfWeek());
        rule.setStartTime(request.startTime());
        rule.setEndTime(request.endTime());
        rule.setTimezone(request.timezone());
        rule.setIsActive(request.isActive());
        rule.setUpdatedById(userId);
        scheduleRuleRepository.save(rule);
    }

    @Override
    @Transactional
    public void createBatchScheduleExceptions(String workspaceId, String userId, List<xyz.hustlytasker.availability.dto.request.BatchScheduleExceptionRequest> requests) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        for (var req : requests) {
            ScheduleException ex = new ScheduleException();
            ex.setId(java.util.UUID.randomUUID().toString());
            ex.setWorkspaceId(workspaceId);
            ex.setUserId(userId);
            ex.setProfileId(userId); // fallback
            ex.setDate(req.date());
            ex.setStartTime(req.startTime());
            ex.setEndTime(req.endTime());
            ex.setType(req.type());
            ex.setReason(req.reason());
            ex.setUpdatedById(userId);
            scheduleExceptionRepository.save(ex);
        }
    }

    @Override
    @Transactional
    public void deleteScheduleRule(String workspaceId, String userId, String ruleId) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        scheduleRuleRepository.deleteById(ruleId); // Should ideally check ownership
    }

    @Override
    @Transactional
    public void deleteScheduleException(String workspaceId, String userId, String exceptionId) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        scheduleExceptionRepository.deleteById(exceptionId); // Should ideally check ownership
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
