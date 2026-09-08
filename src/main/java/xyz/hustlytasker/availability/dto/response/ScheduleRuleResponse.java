package xyz.hustlytasker.availability.dto.response;

public record ScheduleRuleResponse(
    String id,
    String userId,
    Integer dayOfWeek,
    String startTime,
    String endTime,
    String timezone,
    Boolean isActive
) {}
