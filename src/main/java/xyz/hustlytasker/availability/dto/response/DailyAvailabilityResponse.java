package xyz.hustlytasker.availability.dto.response;

import java.time.LocalDateTime;
import java.util.Map;

public record DailyAvailabilityResponse(
    String id,
    String userId,
    LocalDateTime date,
    Map<String, String> schedule24slot
) {}
