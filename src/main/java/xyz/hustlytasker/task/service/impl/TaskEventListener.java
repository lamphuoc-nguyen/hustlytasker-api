package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.event.WorkspaceHardDeletedEvent;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class TaskEventListener {

    private final TaskRepository taskRepository;

    // Payroll period round A (KE-HOACH-KY-LUONG §2.7, Q7): Roll over is gone — POST /workspaces/{id}/rollover, its event and
    // the copy of the live tasks into the next month's workspace. A month is now a payroll period (payroll module); at Close
    // the unfinished tasks move to an open period (a relabel, never a copy). Rollover's history rows (Trigger.ROLLOVER,
    // "rolledOverFrom:<id>") stay readable, and the deadline sweep still skips the sources they name.

    // CỐ Ý KHÔNG @Transactional: nếu cả vòng lặp nằm trong 1 transaction thì delete chỉ được flush lúc
    // commit — tức sau khi vòng lặp (và mọi try/catch trong nó) đã chạy xong. Một task có Rating
    // (FK ON DELETE RESTRICT) sẽ rollback TOÀN BỘ các delete khác và ném ngược ra publishEvent, nơi
    // hardDeleteExpiredWorkspaces chỉ bắt DataIntegrityViolationException nên có thể chết cả lượt quét.
    // Không có transaction bao ngoài ⇒ mỗi taskRepository.delete() tự mở/commit transaction riêng
    // (SimpleJpaRepository), vi phạm RESTRICT ném ra ngay tại chính lời gọi đó và try/catch dưới đây
    // mới thật sự cô lập được 1 task hỏng. Cùng lý do với comment per-workspace ở WorkspaceServiceImpl.
    @EventListener
    public void onWorkspaceHardDeleted(WorkspaceHardDeletedEvent event) {
        log.info("[EVENT] Handling workspace hard delete for {}", event.getWorkspaceId());

        // Toàn bộ task của workspace, KỂ CẢ task đã lưu trữ/đã huỷ — dùng findByWorkspaceIdWithFilters
        // ở đây là sai: query đó hardcode isArchived=false cho B4, tức bỏ sót đúng tập task tồn đọng
        // nhiều nhất và để lại chúng thành row mồ côi (Task.workspaceId là ON DELETE SET NULL).
        List<Task> tasksToDelete = taskRepository.findByWorkspaceId(event.getWorkspaceId());

        int deleted = 0;
        for (Task task : tasksToDelete) {
            try {
                taskRepository.delete(task);
                deleted++;
            } catch (DataIntegrityViolationException e) {
                // Rating.taskId là ON DELETE RESTRICT (F2, bẫy đã biết trước): task có Rating không xoá
                // cứng được. Giữ lại, ghi log để dọn tay — không để 1 task chặn cả workspace.
                log.error("[EVENT] Hard delete blocked for task {} (likely Rating FK RESTRICT), leaving it in place", task.getId(), e);
            }
        }
        log.info("[EVENT] Hard deleted {}/{} tasks of workspace {}", deleted, tasksToDelete.size(), event.getWorkspaceId());
    }
}
