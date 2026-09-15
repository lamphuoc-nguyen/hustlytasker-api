package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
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

import java.time.LocalDateTime;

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
    @Operation(summary = "Gợi ý MEMBER ít task mở nhất mà việc giao sẽ được chấp nhận (không khoá, không rank D, rảnh lúc deadline; "
            + "yêu cầu ADMIN+, gói có VELOX)")
    public ResponseEntity<ApiResponse<AssigneeSuggestionResponse>> suggestAssignee(
            @PathVariable String workspaceId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime deadline,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(veloxHelperService.suggestAssignee(userId, workspaceId, deadline)));
    }
}
