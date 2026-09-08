package xyz.hustlytasker.availability.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.availability.entity.ScheduleException;
import java.time.LocalDateTime;
import java.util.List;

public interface ScheduleExceptionRepository extends JpaRepository<ScheduleException, String> {
    List<ScheduleException> findByWorkspaceIdAndUserIdAndDateBetween(String workspaceId, String userId, LocalDateTime start, LocalDateTime end);
    List<ScheduleException> findByWorkspaceIdAndUserIdInAndDateBetween(String workspaceId, List<String> userIds, LocalDateTime start, LocalDateTime end);
    List<ScheduleException> findByWorkspaceIdAndDateBetween(String workspaceId, LocalDateTime start, LocalDateTime end);

    /**
     * Xoá có phạm vi — xem javadoc cùng tên trên {@code ScheduleRuleRepository} cho lý lẽ đầy đủ
     * (ba cột chặn ba lối tấn công, và vì sao là derived delete chứ không {@code @Modifying}).
     */
    long deleteByIdAndWorkspaceIdAndUserId(String id, String workspaceId, String userId);
}
