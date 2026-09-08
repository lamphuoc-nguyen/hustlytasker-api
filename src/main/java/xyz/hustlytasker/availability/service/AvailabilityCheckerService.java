package xyz.hustlytasker.availability.service;

import java.time.LocalDateTime;

public interface AvailabilityCheckerService {
    boolean isAvailable(String workspaceId, String userId, LocalDateTime time);
}
