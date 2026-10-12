package xyz.hustlytasker.tenant.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.dto.request.UpdateWorkspaceSettingsRequest;
import xyz.hustlytasker.tenant.dto.response.WorkspaceSettingsResponse;
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;

@RestController
@RequiredArgsConstructor
@Tag(name = "Workspace Settings API", description = "Velox — chính sách review và công tắc automation của workspace (quyền editor, duyệt nội bộ mỗi vòng, C1-C3, T1-T5)")
public class WorkspaceSettingsController {

    private final WorkspaceSettingsService workspaceSettingsService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/settings")
    @Operation(summary = "Đọc chính sách review của workspace (MEMBER+) — chưa lưu bao giờ ⇒ giá trị mặc định")
    public ResponseEntity<ApiResponse<WorkspaceSettingsResponse>> get(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(workspaceSettingsService.get(userId, workspaceId)));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/settings")
    @Operation(summary = "Đổi chính sách review / công tắc automation (ADMIN+, workspace ACTIVE, khoá ghi theo gói). Field null = giữ nguyên; mỗi field đổi ghi một dòng nhật ký admin; số ngày nhắc T5 phải 1..30")
    public ResponseEntity<ApiResponse<WorkspaceSettingsResponse>> update(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdateWorkspaceSettingsRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(workspaceSettingsService.update(userId, workspaceId, request)));
    }
}
