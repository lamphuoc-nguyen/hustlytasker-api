package xyz.hustlytasker.task.service;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.request.SaveHookGraphRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.dto.response.TaskBatchResultResponse;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskRawFootageResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;

public interface TaskService {

    TaskResponse createTask(String callerUserId, String workspaceId, CreateTaskRequest request);

    // Sửa thông tin task — KHÔNG đụng status/assignee (D1/C1/C2 có CAS + guard riêng). Field null
    // trong request nghĩa là "giữ nguyên", không phải "xoá" — merge với giá trị hiện có trước khi CAS.
    TaskResponse updateTask(String callerUserId, String taskId, UpdateTaskRequest request);

    /** Task Pricing: client price in its currency (converted at the current rate) and the editor's pay. ADMIN+. */
    TaskResponse updatePricing(String callerUserId, String taskId, xyz.hustlytasker.task.dto.request.UpdateTaskPricingRequest request);

    /** V32 — file the task into a folder of its own project; {@code folderId} null = back to the top level. ADMIN+. */
    TaskResponse setProjectFolder(String callerUserId, String taskId, String folderId, Integer version);

    TaskBatchResultResponse createTaskBatch(String callerUserId, String workspaceId, CreateTaskBatchRequest request);

    default Page<TaskListItemResponse> getTasks(String callerUserId, String workspaceId, String status, String assigneeId, Pageable pageable) {
        return getTasks(callerUserId, workspaceId, status, assigneeId, null, pageable);
    }

    /**
     * {@code clientId} (Velox project page) narrows the list to one client — for a root client that includes
     * its ACTIVE sub-clients (a brand page shows its campaigns' tasks too). A client outside the workspace's
     * profile yields an empty page, not an error, so the filter can't be used to probe client ids.
     */
    default Page<TaskListItemResponse> getTasks(String callerUserId, String workspaceId, String status, String assigneeId,
                                                Integer clientId, Pageable pageable) {
        return getTasks(callerUserId, workspaceId, status, assigneeId, clientId, TaskListFilter.NONE, pageable);
    }

    /** VX-D27 — the same list, also narrowed by several assignees (or nobody) and task kinds. */
    Page<TaskListItemResponse> getTasks(String callerUserId, String workspaceId, String status, String assigneeId,
                                        Integer clientId, TaskListFilter filter, Pageable pageable);

    /**
     * BG7 D1 — tìm task trong workspace theo title (chứa {@code text}, không phân biệt hoa thường; {@code %} và {@code _} là chữ
     * thường, không phải wildcard). Cùng guard + che tiền như {@link #getTasks}; bỏ task lưu trữ. {@code text} trống ⇒ trang rỗng.
     */
    Page<TaskListItemResponse> searchTasks(String callerUserId, String workspaceId, String text, Pageable pageable);

    TaskResponse getTask(String callerUserId, String taskId);

    // A4: version của client là bắt buộc cho cả 2 đường — CAS mà so version vừa đọc trong cùng
    // transaction thì không bao giờ phát hiện được lost update.
    TaskResponse assignTask(String callerUserId, String taskId, AssignTaskRequest request);

    TaskResponse unassignTask(String callerUserId, String taskId, Integer expectedVersion);

    TaskResponse updateTaskStatus(String callerUserId, String taskId, UpdateTaskStatusRequest request);

    // E3 — endpoint riêng chứ không đi qua updateTaskStatus: trạng thái đích do assignee quyết định
    // (C4), và có điều kiện tiên quyết "nguồn phải là Đã huỷ". Caller không tự chọn được đích, nên
    // ép qua PATCH /status là bắt client đoán status — đúng chỗ bất biến C4 từng bị phá.
    TaskResponse restoreCancelledTask(String callerUserId, String taskId, Integer expectedVersion);

    Page<TaskListItemResponse> getCancelledTasks(String callerUserId, String workspaceId, Pageable pageable);

    // B3 (saveHookGraph, message #11-14): upsert TaskRawFootage.manualGraph — quan hệ 1-1 với Task
    // (UNIQUE INDEX ở DB), nên gọi 2 lần với 2 manualGraph khác nhau là GHI ĐÈ, không tạo thêm row.
    TaskRawFootageResponse saveRawFootage(String callerUserId, String taskId, SaveHookGraphRequest request);
}
