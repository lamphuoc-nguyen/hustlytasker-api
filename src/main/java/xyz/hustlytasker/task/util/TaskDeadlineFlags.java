package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Spec v2 §9.6/§13 (W2) — puts the workspace's switch C3 into the {@code overdue} flag of a task response. The DTOs' own
 * {@code fromEntity(task)} cannot read a switch and assume C3 off (the default, V70); the read paths that show tasks to staff
 * (list, search, detail) and the single-task write responses (a move, Start/Submit/Confirm fix, assign, edit...) pass
 * through here, so a workspace that switched C3 off sees no D2 flag — only the status Quá hạn, which is a status and not
 * the switch's doing — and a card does not show the flag after a drag only to lose it on the next read. One settings
 * read per call, and none when nothing on the page could be flagged anyway. "Now" is UTC
 * ({@link TaskDeadlines#now}); the responses carry the deadline as an instant (V103).
 */
@Component
@RequiredArgsConstructor
public class TaskDeadlineFlags {

    private final AutomationSwitches automationSwitches;
    private final Clock clock;

    /** One task response, its workspace's C3. Same object back. */
    public TaskResponse apply(TaskResponse res) {
        if (res == null) {
            return null;
        }
        LocalDateTime now = TaskDeadlines.now(clock);
        boolean c3 = !needsSwitch(res.getStatus(), res.getDeadline(), now) || automationSwitches.c3(res.getWorkspaceId());
        res.setOverdue(TaskDeadlines.isOverdue(res.getStatus(), res.getDeadline(), now, c3));
        res.setDeadlinePassed(TaskDeadlines.deadlinePassed(res.getDeadline(), now));
        return res;
    }

    /** A page of one workspace's tasks (every list is per workspace). Same page back, items updated in place. */
    public Page<TaskListItemResponse> apply(String workspaceId, Page<TaskListItemResponse> page) {
        if (page == null || page.isEmpty()) {
            return page;
        }
        LocalDateTime now = TaskDeadlines.now(clock);
        boolean anyCandidate = page.stream().anyMatch(r -> needsSwitch(r.getStatus(), r.getDeadline(), now));
        boolean c3 = !anyCandidate || automationSwitches.c3(workspaceId);
        page.forEach(r -> {
            r.setOverdue(TaskDeadlines.isOverdue(r.getStatus(), r.getDeadline(), now, c3));
            r.setDeadlinePassed(TaskDeadlines.deadlinePassed(r.getDeadline(), now));
        });
        return page;
    }

    /** Would C3 change the answer? Only for a past-due task that is not already Quá hạn. */
    private static boolean needsSwitch(String status, java.time.Instant deadline, LocalDateTime now) {
        return !TaskStatusCatalog.OVERDUE.equals(status) && TaskDeadlines.deadlinePassed(deadline, now);
    }
}
