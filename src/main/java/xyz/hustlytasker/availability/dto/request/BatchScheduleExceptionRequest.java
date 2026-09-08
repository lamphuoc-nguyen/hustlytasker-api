package xyz.hustlytasker.availability.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import xyz.hustlytasker.availability.entity.ScheduleExceptionType;
import java.time.LocalDateTime;

public record BatchScheduleExceptionRequest(
    @NotNull LocalDateTime date,
    @NotBlank String startTime,
    @NotBlank String endTime,
    @NotNull ScheduleExceptionType type,
    String reason
) {}
