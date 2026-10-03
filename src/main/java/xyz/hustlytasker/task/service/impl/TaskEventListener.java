package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.event.WorkspaceHardDeletedEvent;
import xyz.hustlytasker.tenant.event.WorkspaceRolledOverEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Slf4j
@Component
@RequiredArgsConstructor
public class TaskEventListener {

    private final TaskRepository taskRepository;
    private final TaskStatusRecorder taskStatusRecorder;

    @EventListener
    @Transactional
    public void onWorkspaceRolledOver(WorkspaceRolledOverEvent event) {
        log.info("[EVENT] Handling workspace rollover from {} to {}", event.getSourceWorkspaceId(), event.getNewWorkspaceId());

        // Lấy tất cả task "còn hoạt động" (không phải Hoàn tất/Đã huỷ, và chưa lưu trữ)
        List<Task> activeTasks = taskRepository.findByWorkspaceIdAndStatusNotInAndIsArchivedFalse(
                event.getSourceWorkspaceId(),
                Set.of(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED)
        );

        List<Task> copies = new ArrayList<>(activeTasks.size());
        for (Task sourceTask : activeTasks) {
            // Copy Task sang Workspace mới với version = 0, reset claimedAt
            Task copiedTask = Task.builder()
                    .title(sourceTask.getTitle())
                    .clientId(sourceTask.getClientId())
                    .assigneeId(sourceTask.getAssigneeId())
                    .deadline(sourceTask.getDeadline())
                    .type(sourceTask.getType())
                    // VX-D26: a script carries on as a script, with its text (a fresh save counter in the new row).
                    .kind(sourceTask.getKind())
                    .document(sourceTask.getDocument())
                    .documentUpdatedAt(sourceTask.getDocumentUpdatedAt())
                    .documentUpdatedById(sourceTask.getDocumentUpdatedById())
                    .value(sourceTask.getValue())
                    .jobPriceUSD(sourceTask.getJobPriceUSD())
                    .wageVND(sourceTask.getWageVND())
                    .exchangeRate(sourceTask.getExchangeRate())
                    // D7: identical inputs (jobPriceUSD/exchangeRate/wageVND all copied unchanged) ⇒
                    // identical profitVND — copy verbatim rather than recomputing.
                    .profitVND(sourceTask.getProfitVND())
                    // V63: the price as quoted, in the client's currency, carries on with the task.
                    .clientCurrency(sourceTask.getClientCurrency())
                    .clientPrice(sourceTask.getClientPrice())
                    .editorCurrency(sourceTask.getEditorCurrency())
                    .editorAmount(sourceTask.getEditorAmount())
                    .references(sourceTask.getReferences())
                    .resources(sourceTask.getResources())
                    .notesVi(sourceTask.getNotesVi())
                    .notesEn(sourceTask.getNotesEn())
                    .fileLink(sourceTask.getFileLink())
                    .collectFilesLink(sourceTask.getCollectFilesLink())
                    .workspaceId(event.getNewWorkspaceId())
                    .profileId(sourceTask.getProfileId())
                    .status(sourceTask.getStatus())
                    // Mang theo assignedById: mọi notification của D1 (TASK_STARTED/TASK_DELIVERED)
                    // đều gated trên assignedById != null, bỏ trống là task copy sang tháng mới câm
                    // lặng suốt vòng đời. claimedAt thì CỐ Ý không copy (task mới, chưa ai nhận lại).
                    .assignedById(sourceTask.getAssignedById())
                    .isArchived(false)
                    .isPenalized(false)
                    .claimSource(ClaimSource.ADMIN)
                    .version(0) // Mới tinh
                    .build();

            copies.add(copiedTask);
        }
        // One insert batch, one flush (at the recorder below) — not one flush per copy: each flush re-checks every task
        // loaded so far, which made a big rollover quadratic inside rollover's 30-second transaction.
        List<Task> saved = taskRepository.saveAll(copies);

        // Spec v2 §14: each copy's first row (from = null), pointing back at the task it carries on, so its history
        // starts with "rolled over" rather than nothing. Same transaction: no copy without its row.
        List<TaskStatusChange> rows = new ArrayList<>(saved.size());
        for (int i = 0; i < saved.size(); i++) {
            rows.add(TaskStatusChange.builder()
                    .taskId(saved.get(i).getId())
                    .from(null)
                    .to(saved.get(i).getStatus())
                    .trigger(TaskStatusHistory.Trigger.ROLLOVER)
                    .actorType(event.getUserId() != null ? TaskStatusHistory.ActorType.USER : TaskStatusHistory.ActorType.SYSTEM)
                    .actorUserId(event.getUserId())
                    .reason("rolledOverFrom:" + activeTasks.get(i).getId())
                    .build());
        }
        taskStatusRecorder.changedAll(rows);
        int count = saved.size();

        // Ghi nhận số lượng task đã copy ngược lại cho event publisher đọc đồng bộ
        event.setTasksCopied(count);
        log.info("[EVENT] Successfully copied {} tasks to new workspace {}", count, event.getNewWorkspaceId());
    }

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
