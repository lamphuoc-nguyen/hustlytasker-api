package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.request.InitiateTaskProjectFileRequest;
import xyz.hustlytasker.review.dto.request.SaveTaskHandoffRequest;
import xyz.hustlytasker.review.dto.response.TaskProjectFileUploadResponse;
import xyz.hustlytasker.review.dto.response.TaskProjectFilesResponse;
import xyz.hustlytasker.review.service.TaskProjectFileService;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@Tag(name = "Task project file API", description = "V61 — the task view's Project file tab: project backups, footage, handoff")
public class TaskProjectFileController {

    private static final String BASE = "/api/v1/tasks/{taskId}/project-files";

    private final TaskProjectFileService projectFileService;

    @GetMapping(BASE)
    @Operation(summary = "Project files (newest first), linked footage and handoff notes (workspace MEMBER+)")
    public ResponseEntity<ApiResponse<TaskProjectFilesResponse>> overview(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(projectFileService.overview(userId, taskId)));
    }

    @PostMapping(BASE)
    @Operation(summary = "Upload ticket for a project file (admin or assignee; 2 GB, 20 backups, plan storage)")
    public ResponseEntity<ApiResponse<TaskProjectFileUploadResponse>> initiate(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody InitiateTaskProjectFileRequest request) {
        return ResponseEntity.ok(ApiResponse.success(projectFileService.initiate(userId, taskId, request)));
    }

    @PostMapping(BASE + "/{fileId}/complete")
    @Operation(summary = "Confirm a project file reached storage (the uploader)")
    public ResponseEntity<ApiResponse<TaskProjectFilesResponse>> complete(
            @PathVariable String taskId,
            @PathVariable String fileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(projectFileService.complete(userId, taskId, fileId)));
    }

    @GetMapping(BASE + "/{fileId}/download-url")
    @Operation(summary = "A 10-minute download link to a project file (workspace MEMBER+)")
    public ResponseEntity<ApiResponse<Map<String, String>>> downloadUrl(
            @PathVariable String taskId,
            @PathVariable String fileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(Map.of("url", projectFileService.downloadUrl(userId, taskId, fileId))));
    }

    @DeleteMapping(BASE + "/{fileId}")
    @Operation(summary = "Delete a project file backup (an admin, or its uploader while on the task)")
    public ResponseEntity<ApiResponse<TaskProjectFilesResponse>> delete(
            @PathVariable String taskId,
            @PathVariable String fileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(projectFileService.delete(userId, taskId, fileId)));
    }

    @PutMapping("/api/v1/tasks/{taskId}/handoff")
    @Operation(summary = "Save the linked footage and handoff notes (admin or assignee)")
    public ResponseEntity<ApiResponse<TaskProjectFilesResponse>> saveHandoff(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SaveTaskHandoffRequest request) {
        return ResponseEntity.ok(ApiResponse.success(projectFileService.saveHandoff(userId, taskId, request)));
    }

    /**
     * The handoff package as one zip. Access is checked before the first byte is written — once the zip has started
     * there is no turning it into a JSON error.
     */
    @GetMapping("/api/v1/tasks/{taskId}/handoff/package")
    @Operation(summary = "Download the handoff package: the current project file and HANDOFF.txt (workspace MEMBER+)")
    public void downloadPackage(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            HttpServletResponse response) throws IOException {
        String fileName = projectFileService.packageFileName(userId, taskId);
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"handoff.zip\"; filename*=UTF-8''"
                + URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20"));
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        projectFileService.writePackage(userId, taskId, response.getOutputStream());
    }
}
