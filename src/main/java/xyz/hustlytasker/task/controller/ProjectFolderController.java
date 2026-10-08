package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.ProjectFolderRequest;
import xyz.hustlytasker.task.dto.response.ProjectFolderResponse;
import xyz.hustlytasker.task.service.ProjectFolderService;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/workspaces/{workspaceId}/project-folders")
@Tag(name = "Project Folder API", description = "Velox — thư mục con trong project để nhóm task (không phải thư mục Storage)")
public class ProjectFolderController {

    private final ProjectFolderService projectFolderService;

    @GetMapping
    @Operation(summary = "Danh sách thư mục (MEMBER+) — clientId bỏ trống ⇒ mọi thư mục của workspace (cây sidebar)")
    public ResponseEntity<ApiResponse<List<ProjectFolderResponse>>> list(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) Integer clientId
    ) {
        return ResponseEntity.ok(ApiResponse.success(projectFolderService.list(userId, workspaceId, clientId)));
    }

    @PostMapping
    @Operation(summary = "Tạo thư mục trong project (ADMIN+). Tên không trùng trong project (1364), tối đa 100 (1365)")
    public ResponseEntity<ApiResponse<ProjectFolderResponse>> create(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ProjectFolderRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(projectFolderService.create(userId, workspaceId, request)));
    }

    @PatchMapping("/{folderId}")
    @Operation(summary = "Đổi tên thư mục (ADMIN+)")
    public ResponseEntity<ApiResponse<ProjectFolderResponse>> rename(
            @PathVariable String workspaceId,
            @PathVariable String folderId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ProjectFolderRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(projectFolderService.rename(userId, workspaceId, folderId, request)));
    }

    @DeleteMapping("/{folderId}")
    @Operation(summary = "Xoá thư mục (ADMIN+) — task trong đó về lại cấp project, không bị xoá")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable String workspaceId,
            @PathVariable String folderId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        projectFolderService.delete(userId, workspaceId, folderId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
