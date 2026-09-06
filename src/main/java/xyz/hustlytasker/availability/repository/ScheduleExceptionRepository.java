package xyz.hustlytasker.availability.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.availability.entity.ScheduleException;
import java.time.LocalDateTime;
import java.util.List;

public interface ScheduleExceptionRepository extends JpaRepository<ScheduleException, String> {
    List<ScheduleException> findByWorkspaceIdAndUserIdAndDateBetween(String workspaceId, String userId, LocalDateTime start, LocalDateTime end);
    List<ScheduleException> findByWorkspaceIdAndUserIdInAndDateBetween(String workspaceId, List<String> userIds, LocalDateTime start, LocalDateTime end);
    List<ScheduleException> findByWorkspaceIdAndDateBetween(String workspaceId, LocalDateTime start, LocalDateTime end);
}
