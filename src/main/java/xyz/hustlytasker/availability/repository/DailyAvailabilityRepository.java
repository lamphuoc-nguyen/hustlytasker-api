package xyz.hustlytasker.availability.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.availability.entity.DailyAvailability;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface DailyAvailabilityRepository extends JpaRepository<DailyAvailability, String> {
    Optional<DailyAvailability> findByWorkspaceIdAndUserIdAndDate(String workspaceId, String userId, LocalDateTime date);
    List<DailyAvailability> findByWorkspaceIdAndUserIdAndDateBetween(String workspaceId, String userId, LocalDateTime start, LocalDateTime end);
    List<DailyAvailability> findByWorkspaceIdAndUserIdInAndDateBetween(String workspaceId, List<String> userIds, LocalDateTime start, LocalDateTime end);
    List<DailyAvailability> findByWorkspaceIdAndDateBetween(String workspaceId, LocalDateTime start, LocalDateTime end);
}
