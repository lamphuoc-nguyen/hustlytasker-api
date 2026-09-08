package xyz.hustlytasker.availability.service;

import xyz.hustlytasker.availability.dto.response.AvailabilityWeekResponse;
import java.time.LocalDateTime;
import java.util.List;

public interface AvailabilityService {
    AvailabilityWeekResponse getMyAvailabilityWeek(String workspaceId, String userId, LocalDateTime start, LocalDateTime end);
    AvailabilityWeekResponse getAdminAvailabilityWeek(String workspaceId, String userId, LocalDateTime start, LocalDateTime end);

    void saveMyDailyAvailability(String workspaceId, String userId, xyz.hustlytasker.availability.dto.request.SaveDailyAvailabilityRequest request);
    void upsertScheduleRule(String workspaceId, String userId, xyz.hustlytasker.availability.dto.request.UpsertScheduleRuleRequest request);
    void createBatchScheduleExceptions(String workspaceId, String userId, List<xyz.hustlytasker.availability.dto.request.BatchScheduleExceptionRequest> requests);
    void deleteScheduleRule(String workspaceId, String userId, String ruleId);
    void deleteScheduleException(String workspaceId, String userId, String exceptionId);
}
