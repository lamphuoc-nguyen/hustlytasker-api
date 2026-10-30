package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.request.DuplicateTaskRequest;
import xyz.hustlytasker.task.dto.request.SaveHookGraphRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.dto.response.TaskBatchResultResponse;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskRawFootageResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.service.TaskListFilter;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.task.util.TaskDuplicateIdempotency;

@RestController
@RequiredArgsConstructor
@Tag(name = "Task API", description = "Quản lý vòng đời Task và batch creation")
public class TaskController {

    private final TaskService taskService;
    private final xyz.hustlytasker.common.fx.FxRateService fxRateService;
    private final TaskDuplicateIdempotency duplicateIdempotency;

    /** The assignee filter's "nobody" choice. */
    private static final String UNASSIGNED = "UNASSIGNED";

    /** The period filter's "no period" choice ({@code ?periodId=none}). */
    static final String WITHOUT_PERIOD = "none";

    @PostMapping("/api/v1/workspaces/{workspaceId}/tasks")
    @Operation(summary = "Tạo mới một Task đơn lẻ (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<TaskResponse>> createTask(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateTaskRequest request
    ) {
        TaskResponse response = taskService.createTask(userId, workspaceId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/tasks/{taskId}/duplicate")
    @Operation(summary = "Nhân bản một Task (yêu cầu ADMIN+, như tạo task) — task mới cùng project/thư mục con/loại; "
            + "include chọn nhóm được chép (mặc định: tất cả trừ assignee). Giá/thù lao được chép cần quyền Money (1615). "
            + "idempotencyKey: gửi lại cùng key = trả lại task đã tạo")
    public ResponseEntity<ApiResponse<TaskResponse>> duplicateTask(
            @PathVariable String workspaceId,
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody(required = false) DuplicateTaskRequest request
    ) {
        DuplicateTaskRequest body = request != null ? request : new DuplicateTaskRequest();
        String key = body.getIdempotencyKey();
        if (key == null || key.isBlank()) {
            return ResponseEntity.ok(ApiResponse.success(taskService.duplicateTask(userId, workspaceId, taskId, body)));
        }
        TaskResponse[] created = new TaskResponse[1];
        TaskDuplicateIdempotency.Outcome outcome = duplicateIdempotency.once(userId, key, () -> {
            created[0] = taskService.duplicateTask(userId, workspaceId, taskId, body);
            return created[0].getId();
        });
        TaskResponse response = outcome.replayed() ? taskService.getTask(userId, outcome.id()) : created[0];
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/tasks/batch")
    @Operation(summary = "Tạo hàng loạt Task - Velox Batch (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<TaskBatchResultResponse>> createTaskBatch(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateTaskBatchRequest request
    ) {
        TaskBatchResultResponse response = taskService.createTaskBatch(userId, workspaceId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/tasks")
    @Operation(summary = "Liệt kê danh sách Task của Workspace có phân trang và bộ lọc (yêu cầu MEMBER+). periodId = một kỳ lương; "
            + "periodId=none = các task chưa có kỳ (Tasks without a period); projectFolderId = các task trong một thư mục con")
    public ResponseEntity<ApiResponse<Page<TaskListItemResponse>>> getTasks(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String assigneeId,
            @RequestParam(required = false) Integer clientId,
            // VX-D27: repeatable; the token "UNASSIGNED" stands for tasks nobody holds.
            @RequestParam(required = false) java.util.List<String> assigneeIds,
            @RequestParam(required = false) java.util.List<TaskKind> kinds,
            // Payroll period round A (§4.4): one period's tasks; the token "none" stands for the tasks without a period.
            @RequestParam(required = false) String periodId,
            // Video review R1 (V08): the tasks filed in one project subfolder — the subfolder keeps its scope in List/Kanban.
            @RequestParam(required = false) String projectFolderId,
            Pageable pageable
    ) {
        java.util.Set<String> people = assigneeIds == null ? java.util.Set.of()
                : assigneeIds.stream().filter(id -> id != null && !id.isBlank() && !UNASSIGNED.equals(id))
                        .collect(java.util.stream.Collectors.toSet());
        boolean unassigned = assigneeIds != null && assigneeIds.contains(UNASSIGNED);
        boolean withoutPeriod = periodId != null && WITHOUT_PERIOD.equalsIgnoreCase(periodId.trim());
        TaskListFilter filter = new TaskListFilter(people, unassigned, kinds == null ? null : java.util.Set.copyOf(kinds))
                .withPeriod(withoutPeriod ? null : periodId, withoutPeriod)
                .withProjectFolder(projectFolderId);
        // BE-SAL (D2): never ordered by pay or price — a Supervisor without Money sees every task here, and the order of a
        // page sorted by wage would rank the masked figures (400 for every caller, like the Global list).
        Page<TaskListItemResponse> response = taskService.getTasks(userId, workspaceId, status, assigneeId, clientId, filter,
                xyz.hustlytasker.task.util.TaskFieldMasker.requireNoMoneySort(pageable));
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/api/v1/tasks/{taskId}")
    @Operation(summary = "Lấy chi tiết Task theo ID (yêu cầu MEMBER+ của Workspace tương ứng)")
    public ResponseEntity<ApiResponse<TaskResponse>> getTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        TaskResponse response = taskService.getTask(userId, taskId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    // Sửa thông tin task — KHÔNG đụng status/assignee, 2 việc đó có endpoint riêng (D1/C1/C2) với
    // guard riêng. ADMIN+ vì phần lớn field sửa được (jobPriceUSD/wageVND) là dữ liệu B5 che theo role.
    @PatchMapping("/api/v1/tasks/{taskId}")
    @Operation(summary = "Sửa thông tin Task (title/deadline/giá/ghi chú...) — không đổi status/assignee (yêu cầu ADMIN+). "
            + "payrollPeriodId: null = giữ, id = chuyển sang kỳ lương đang mở (1603/1604), không xoá được kỳ")
    public ResponseEntity<ApiResponse<TaskResponse>> updateTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdateTaskRequest request
    ) {
        TaskResponse response = taskService.updateTask(userId, taskId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PatchMapping("/api/v1/tasks/{taskId}/pricing")
    @Operation(summary = "Sửa giá task — giá khách theo đơn vị tiền của khách (quy đổi theo tỉ giá hiện hành) và thù lao editor (VND) (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<TaskResponse>> updatePricing(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody xyz.hustlytasker.task.dto.request.UpdateTaskPricingRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskService.updatePricing(userId, taskId, request)));
    }

    @GetMapping("/api/v1/exchange-rates")
    @Operation(summary = "Tỉ giá quy đổi sang VND của các đơn vị tiền tính giá cho khách (cache 30 phút)")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.task.dto.response.ExchangeRatesResponse>> exchangeRates() {
        return ResponseEntity.ok(ApiResponse.success(
                xyz.hustlytasker.task.dto.response.ExchangeRatesResponse.from(fxRateService.current())));
    }

    @PatchMapping("/api/v1/tasks/{taskId}/assignee")
    @Operation(summary = "Giao Task cho editor (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<TaskResponse>> assignTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody AssignTaskRequest request
    ) {
        TaskResponse response = taskService.assignTask(userId, taskId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    // version đi qua query param vì DELETE không mang body — vẫn bắt buộc, cùng hợp đồng CAS (A4)
    // với PATCH assignee và PATCH status.
    @DeleteMapping("/api/v1/tasks/{taskId}/assignee")
    @Operation(summary = "Thu hồi Task / hủy giao editor (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<TaskResponse>> unassignTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam Integer version
    ) {
        TaskResponse response = taskService.unassignTask(userId, taskId, version);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PatchMapping("/api/v1/tasks/{taskId}/status")
    @Operation(summary = "Cập nhật trạng thái Task — menu hoặc kéo thả (via = MENU | DRAG). Admin chuyển tự do (trừ mở lại task "
            + "đã đóng ngoài thao tác trên chính task, và vào A5-A7 khi chưa có link khách); editor chỉ chuyển task của mình giữa "
            + "Sản xuất và Duyệt nội bộ, và không chuyển được khi agency bật khoá T4")
    public ResponseEntity<ApiResponse<TaskResponse>> updateTaskStatus(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdateTaskStatusRequest request
    ) {
        TaskResponse response = taskService.updateTaskStatus(userId, taskId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    // Spec v2 §10 guided buttons (W4): the editor's way forward that switch T4 never locks. Each one IS its move — the
    // client sends only the version (and, for Submit, the link) — so it can't be used to go anywhere else.
    @PostMapping("/api/v1/tasks/{taskId}/start")
    @Operation(summary = "Bắt đầu — Nhận task → Đang thực hiện (chỉ người được giao; chạy cả khi bật khoá T4)")
    public ResponseEntity<ApiResponse<TaskResponse>> startTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody xyz.hustlytasker.task.dto.request.GuidedTaskRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskService.startTask(userId, taskId, request.getVersion())));
    }

    @PostMapping("/api/v1/tasks/{taskId}/submit")
    @Operation(summary = "Nộp bài — Đang thực hiện / Revision / Đã sửa feedback (nội bộ) → Đã nộp video (nội bộ), kèm productLink "
            + "tuỳ chọn (người được giao hoặc admin; không từ Nhận task hay Quá hạn; chạy cả khi bật khoá T4)")
    public ResponseEntity<ApiResponse<TaskResponse>> submitTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody xyz.hustlytasker.task.dto.request.SubmitTaskRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskService.submitTask(userId, taskId, request)));
    }

    @PostMapping("/api/v1/tasks/{taskId}/confirm-fix")
    @Operation(summary = "Xác nhận đã sửa cho task tài liệu — A3 → A4, A6 → A7, đóng các ghi chú còn mở, báo quản lý (người được "
            + "giao hoặc admin; task video xác nhận trên trang review)")
    public ResponseEntity<ApiResponse<TaskResponse>> confirmDocumentFix(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody xyz.hustlytasker.task.dto.request.GuidedTaskRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskService.confirmDocumentFix(userId, taskId, request.getVersion())));
    }

    // E3 khôi phục task đã huỷ. Không có body: status đích không do client chọn mà suy từ assignee
    // (C4), nên tham số duy nhất cần là version cho CAS.
    @PostMapping("/api/v1/tasks/{taskId}/restore")
    @Operation(summary = "Khôi phục Task đã huỷ — status quay về Nhận task/Đang đợi giao tuỳ assignee (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<TaskResponse>> restoreCancelledTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam Integer version
    ) {
        TaskResponse response = taskService.restoreCancelledTask(userId, taskId, version);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    // B3 — quan hệ 1-1 với Task (upsert): gọi lại endpoint này với manualGraph khác là GHI ĐÈ bản cũ,
    // không tạo thêm bản ghi. Endpoint riêng, không nhét vào B1/B2 (1 endpoint làm 1 việc).
    @PostMapping("/api/v1/tasks/{taskId}/raw-footage")
    @Operation(summary = "Lưu Multi-Hook Map thủ công (manualGraph) cho Task — upsert (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<TaskRawFootageResponse>> saveRawFootage(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SaveHookGraphRequest request
    ) {
        TaskRawFootageResponse response = taskService.saveRawFootage(userId, taskId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/tasks/cancelled")
    @Operation(summary = "Lấy danh sách các Task đã hủy của Workspace (yêu cầu ADMIN+)")
    public ResponseEntity<ApiResponse<Page<TaskListItemResponse>>> getCancelledTasks(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            Pageable pageable
    ) {
        // BE-SAL (D2): same rule as the task list — no order by pay or price.
        Page<TaskListItemResponse> response = taskService.getCancelledTasks(userId, workspaceId,
                xyz.hustlytasker.task.util.TaskFieldMasker.requireNoMoneySort(pageable));
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
