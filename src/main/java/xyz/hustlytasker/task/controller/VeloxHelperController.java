package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.response.AssigneeSuggestionResponse;
import xyz.hustlytasker.task.dto.response.LastTaskNoteResponse;
import xyz.hustlytasker.task.service.VeloxHelperService;


// AF F6 (N48 (3)) — hai helper chỉ-đọc của màn Velox. data: null = không có gì để trả (không phải lỗi).
@RestController
@RequiredArgsConstructor
@Tag(name = "Velox Helper API", description = "Kế thừa ghi chú theo client và gợi ý người nhận task cho màn tạo task nhanh")
public class VeloxHelperController {

    private final VeloxHelperService veloxHelperService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/clients/{clientId}/last-task-note")
    @Operation(summary = "Ghi chú mới nhất của client trong các workspace của profile mà bạn là thành viên (yêu cầu ADMIN+, gói có VELOX)")
    public ResponseEntity<ApiResponse<LastTaskNoteResponse>> lastTaskNote(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(veloxHelperService.lastTaskNote(userId, workspaceId, clientId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/assignee-suggestion")
    @Operation(summary = "Gợi ý MEMBER ít task mở nhất mà việc giao sẽ được chấp nhận (không khoá, rảnh lúc deadline; "
            + "yêu cầu ADMIN+, gói có VELOX)")
    public ResponseEntity<ApiResponse<AssigneeSuggestionResponse>> suggestAssignee(
            @PathVariable String workspaceId,
            // V103: the deadline of the task about to be created, in the task API's format (ISO-8601 with an offset, Z, or the
            // legacy zone-less Vietnam wall time; or deadlineDate for an all-day one) — 400 when malformed.
            @RequestParam(required = false) String deadline,
            @RequestParam(required = false) String deadlineDate,
            @RequestParam(required = false) Boolean deadlineAllDay,
            @RequestParam(required = false) String deadlineTimeZone,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(veloxHelperService.suggestAssignee(userId, workspaceId,
                deadline, deadlineDate, deadlineAllDay, deadlineTimeZone)));
    }
}
