package xyz.hustlytasker.availability.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.availability.entity.ScheduleRule;
import java.util.List;

public interface ScheduleRuleRepository extends JpaRepository<ScheduleRule, String> {
    List<ScheduleRule> findByWorkspaceIdAndUserId(String workspaceId, String userId);
    List<ScheduleRule> findByWorkspaceIdAndUserIdIn(String workspaceId, List<String> userIds);
    List<ScheduleRule> findByWorkspaceId(String workspaceId);
}
