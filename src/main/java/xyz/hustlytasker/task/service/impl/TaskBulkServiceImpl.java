package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskAssignRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskFolderRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskItem;
import xyz.hustlytasker.task.dto.request.BulkTaskLinks;
import xyz.hustlytasker.task.dto.request.BulkTaskStatusRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskUpdateRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.dto.response.TaskBulkResultResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.TaskBulkService;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusOrigin;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * AF Giai đoạn F — xem {@link TaskBulkService}.
 *
 * <p><b>KHÔNG {@code @Transactional}, có chủ đích.</b> Mỗi task gọi đường lẻ qua proxy bean {@link TaskService} ⇒ mỗi task một
 * transaction (D-AF-24). Bọc cả lô trong một transaction thì lỗi nghiệp vụ của dòng đầu tiên đánh dấu rollback-only và cả lô
 * vỡ {@code UnexpectedRollbackException} — đúng thứ "một id hỏng không làm hỏng cả lô" cấm. Gọi đường lẻ chứ không gộp một câu
 * {@code UPDATE … IN}: guard, C4, D2, CAS {@code version}, chốt kỳ lương, thông báo/thư và audit của đường lẻ tự có ở lô, kể cả luật
 * thêm vào đường lẻ sau này.
 *
 * <p>Thứ tự (D-AF-22): chặn cả request trước vòng — rate limit, Workspace ADMIN (LOCKED ⇒ 1271), workspace ACTIVE, khoá ghi gói, id trùng.
 * Rồi lọc id theo workspace ĐƯỜNG DẪN: đường lẻ chỉ hỏi "caller có ở workspace của task không", nên ADMIN của hai workspace gửi task của B
 * vào lô của A thì đường lẻ vẫn cho qua.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskBulkServiceImpl implements TaskBulkService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final TaskService taskService;
    private final TaskRepository taskRepository;
    private final TaskAccessGuard taskAccessGuard;
    private final WorkspaceAccessService workspaceAccessService;
    private final EntitlementsService entitlementsService;
    private final RateLimitService rateLimitService;

    @FunctionalInterface
    private interface ItemWrite {
        TaskResponse apply(BulkTaskItem item);
    }

    @Override
    public TaskBulkResultResponse updateStatus(String callerUserId, String workspaceId, BulkTaskStatusRequest request) {
        preflight(callerUserId, workspaceId, request.getItems());
        // Dòng đầu của đường lẻ — status sai thì mọi dòng đều sai, nên trả một lỗi cho cả request thay vì N dòng 1127.
        if (!TaskStatusCatalog.isValidStatus(request.getStatus())) {
            throw new AppException(ErrorCode.TASK_INVALID_STATUS);
        }
        // Spec v2 §14: each row's history is written by the single-task path; this only tells it the move was a bulk one.
        // W4: the same declaration makes the guard treat each row as a BULK move — a closed task is not reopened in bulk
        // (R1) and A5-A7 need a live client link — refused per row, so the rest of the batch still goes through.
        return TaskStatusOrigin.call(TaskStatusHistory.Trigger.BULK, TaskStatusHistory.ActorType.USER, () ->
                run("STATUS", callerUserId, workspaceId, request.getItems(), item ->
                        taskService.updateTaskStatus(callerUserId, item.getTaskId(), UpdateTaskStatusRequest.builder()
                                .status(request.getStatus())
                                .notes(request.getNotes())
                                .version(item.getVersion())
                                .build())));
    }

    @Override
    public TaskBulkResultResponse assign(String callerUserId, String workspaceId, BulkTaskAssignRequest request) {
        preflight(callerUserId, workspaceId, request.getItems());
        String assigneeId = request.getAssigneeId();
        // Assigning moves the status too (R4) — recorded by the single-task path as a bulk move. Unassigning (assigneeId
        // omitted) returns each task to the queue through unassignTask, which also clears its deadline (R3').
        return TaskStatusOrigin.call(TaskStatusHistory.Trigger.BULK, TaskStatusHistory.ActorType.USER, () ->
                run("ASSIGN", callerUserId, workspaceId, request.getItems(), item -> assigneeId != null
                        ? taskService.assignTask(callerUserId, item.getTaskId(), AssignTaskRequest.builder()
                                .assigneeId(assigneeId)
                                .version(item.getVersion())
                                .build())
                        : taskService.unassignTask(callerUserId, item.getTaskId(), item.getVersion())));
    }

    @Override
    public TaskBulkResultResponse update(String callerUserId, String workspaceId, BulkTaskUpdateRequest request) {
        preflight(callerUserId, workspaceId, request.getItems());
        BulkTaskLinks links = request.getLinks();
        boolean touchesResources = links != null && links.touchesResources();
        boolean touchesReferences = links != null && links.touchesReferences();
        if (!request.hasPlainField() && !touchesResources && !touchesReferences) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        // QA R3 VQ-05: value and wageVND are one wage — a request where they disagree is wrong for every row, so ONE 1601 for
        // the request (nothing written) instead of N failed rows. One of them alone sets both, row by row, in updateTask.
        xyz.hustlytasker.task.util.TaskWageFigure.of(request.getValue(), request.getWageVND());
        return run("UPDATE", callerUserId, workspaceId, request.getItems(), item -> {
            UpdateTaskRequest.UpdateTaskRequestBuilder patch = UpdateTaskRequest.builder()
                    .deadline(request.getDeadline())
                    .type(request.getType())
                    .value(request.getValue())
                    .jobPriceUSD(request.getJobPriceUSD())
                    .wageVND(request.getWageVND())
                    .exchangeRate(request.getExchangeRate())
                    .notesVi(request.getNotesVi())
                    .notesEn(request.getNotesEn())
                    .fileLink(request.getFileLink())
                    .collectFilesLink(request.getCollectFilesLink())
                    // Payroll period round A: MCP bulk_update's period — updateTask's move (checked per row).
                    .payrollPeriodId(request.getPayrollPeriodId())
                    .version(item.getVersion());
            if (touchesResources || touchesReferences) {
                // Đọc NGAY trước đường lẻ, không dùng bản nạp ở đầu lô: gốc merge phải là đúng trạng thái ở version client gửi. Một lượt
                // ghi chen sau lần đọc này đã tăng version ⇒ CAS của đường lẻ thua ⇒ dòng 1128, không ghi đè link của lượt kia.
                Task current = taskRepository.findById(item.getTaskId())
                        .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
                // The same merge create uses for its `links` (QA VQ-16) — one owner of the packing.
                if (touchesResources) {
                    patch.resources(links.mergeIntoResources(current.getResources()));
                }
                if (touchesReferences) {
                    patch.references(links.mergeIntoReferences(current.getReferences()));
                }
            }
            return taskService.updateTask(callerUserId, item.getTaskId(), patch.build());
        });
    }

    @Override
    public TaskBulkResultResponse setFolder(String callerUserId, String workspaceId, BulkTaskFolderRequest request) {
        preflight(callerUserId, workspaceId, request.getItems());
        String folderId = request.getProjectFolderId();
        return run("FOLDER", callerUserId, workspaceId, request.getItems(), item ->
                taskService.setProjectFolder(callerUserId, item.getTaskId(), folderId, item.getVersion()));
    }

    @Override
    public TaskBulkResultResponse setPeriod(String callerUserId, String workspaceId,
                                            xyz.hustlytasker.task.dto.request.BulkTaskPeriodRequest request) {
        preflight(callerUserId, workspaceId, request.getItems());
        String periodId = request.getPayrollPeriodId().trim();
        // Each row on the single path: the target is re-checked per row (OPEN, this workspace) under that row's period locks,
        // so a period locked half-way through the batch refuses the rest of the rows (1604), never half-moves one.
        return run("PERIOD", callerUserId, workspaceId, request.getItems(), item ->
                taskService.setPayrollPeriod(callerUserId, item.getTaskId(), periodId, item.getVersion()));
    }

    private void preflight(String callerUserId, String workspaceId, List<BulkTaskItem> items) {
        if (!rateLimitService.isTaskBulkActionAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = taskAccessGuard.loadActiveWorkspace(workspaceId);
        // GRACE/LOCKED ⇒ một lỗi cho cả request. Để từng dòng tự nổ thì response là 200 kèm N dòng 1270 — FE đọc thành "thành công một
        // phần" cho một thao tác không ghi được gì.
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        Set<String> seen = new HashSet<>();
        for (BulkTaskItem item : items) {
            if (!seen.add(item.getTaskId())) {
                throw new AppException(ErrorCode.BAD_REQUEST);
            }
        }
    }

    private TaskBulkResultResponse run(String operation, String callerUserId, String workspaceId, List<BulkTaskItem> items,
                                       ItemWrite write) {
        Set<String> inWorkspace = taskRepository
                .findAllByIdInAndWorkspaceId(items.stream().map(BulkTaskItem::getTaskId).toList(), workspaceId)
                .stream()
                .map(Task::getId)
                .collect(Collectors.toSet());

        List<TaskBulkResultResponse.Row> rows = new ArrayList<>(items.size());
        int succeeded = 0;
        for (BulkTaskItem item : items) {
            if (!inWorkspace.contains(item.getTaskId())) {
                rows.add(failed(item, ErrorCode.TASK_NOT_FOUND));
                continue;
            }
            try {
                TaskResponse written = write.apply(item);
                rows.add(TaskBulkResultResponse.Row.builder()
                        .taskId(item.getTaskId())
                        .ok(true)
                        .version(written.getVersion())
                        .build());
                succeeded++;
            } catch (AppException e) {
                rows.add(failed(item, e.getErrorCode()));
            } catch (RuntimeException e) {
                // Các dòng trước đã commit — ném 500 cho cả request là nói dối về dữ liệu. Ghi log đầy đủ, báo đúng dòng này.
                log.error("[AF F1] bulk {} failed unexpectedly on task {} in workspace {}", operation, item.getTaskId(), workspaceId, e);
                rows.add(failed(item, ErrorCode.INTERNAL_SERVER_ERROR));
            }
        }

        int failed = items.size() - succeeded;
        // Một dòng tổng cho cả lượt; từng task vẫn có dòng audit riêng của đường lẻ.
        AUDIT_LOG.info("event=TASK_BULK_" + operation + " userId={} workspaceId={} requested={} succeeded={} failed={}",
                callerUserId, workspaceId, items.size(), succeeded, failed);

        return TaskBulkResultResponse.builder()
                .requested(items.size())
                .succeeded(succeeded)
                .failed(failed)
                .results(rows)
                .build();
    }

    private static TaskBulkResultResponse.Row failed(BulkTaskItem item, ErrorCode errorCode) {
        return TaskBulkResultResponse.Row.builder()
                .taskId(item.getTaskId())
                .ok(false)
                .code(errorCode.getCode())
                .message(errorCode.getMessage())
                .build();
    }
}
