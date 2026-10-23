package xyz.hustlytasker.task.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import xyz.hustlytasker.notification.entity.Notification;

import java.time.LocalDateTime;
import java.util.List;

/**
 * The workspace's Notification log (Timeliner parity): what the team was told about this workspace's tasks. Read-only,
 * and scoped through the task — a notification belongs to a person, so one about another workspace's task (or about
 * no task) never shows here.
 */
public interface NotificationLogRepository extends Repository<Notification, String> {

    /**
     * Rows of {@code [Notification, taskTitle, taskClientId]}, newest first, older than {@code before}. BE-SAL: the task's
     * client decides whether the caller's VIEW_MONEY covers a wage quoted in a notice addressed to someone else.
     */
    @Query("""
            SELECT n, t.title, t.clientId FROM Notification n, Task t
             WHERE n.taskId = t.id AND t.workspaceId = :workspaceId AND n.createdAt < :before
             ORDER BY n.createdAt DESC
            """)
    List<Object[]> findPage(@Param("workspaceId") String workspaceId, @Param("before") LocalDateTime before,
                            Pageable page);
}
