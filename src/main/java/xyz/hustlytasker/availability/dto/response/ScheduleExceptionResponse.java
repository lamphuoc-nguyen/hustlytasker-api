package xyz.hustlytasker.availability.dto.response;

import xyz.hustlytasker.availability.entity.ScheduleExceptionType;
import java.time.LocalDateTime;

public record ScheduleExceptionResponse(
    String id,
    String userId,
    LocalDateTime date,
    String startTime,
    String endTime,
    ScheduleExceptionType type,
    String reason
) {}
