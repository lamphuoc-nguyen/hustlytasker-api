package xyz.hustlytasker.availability.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record UpsertScheduleRuleRequest(
    @NotNull @Min(1) @Max(7) Integer dayOfWeek,
    @NotBlank String startTime,
    @NotBlank String endTime,
    @NotBlank String timezone,
    @NotNull Boolean isActive
) {}
