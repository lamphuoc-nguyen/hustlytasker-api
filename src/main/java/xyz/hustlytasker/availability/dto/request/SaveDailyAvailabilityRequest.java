package xyz.hustlytasker.availability.dto.request;

import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;
import java.util.Map;

public record SaveDailyAvailabilityRequest(
    @NotNull(message = "Date is required")
    LocalDateTime date,
    
    @NotNull(message = "Schedule map is required")
    Map<String, String> schedule24slot
) {}
