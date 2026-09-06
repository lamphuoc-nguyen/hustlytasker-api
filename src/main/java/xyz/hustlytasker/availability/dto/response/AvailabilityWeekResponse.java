package xyz.hustlytasker.availability.dto.response;

import java.util.List;

public record AvailabilityWeekResponse(
    List<ScheduleRuleResponse> rules,
    List<ScheduleExceptionResponse> exceptions,
    List<DailyAvailabilityResponse> dailyRecords
) {}
