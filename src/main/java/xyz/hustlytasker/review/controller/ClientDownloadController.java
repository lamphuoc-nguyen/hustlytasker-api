package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.response.ClientDownloadGrantResponse;
import xyz.hustlytasker.review.service.ClientDownloadGrantService;

import java.util.Map;

/** VX-R02 — the per-task download grant the MANUAL policy needs. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Client downloads", description = "VX-R02 — mở/đóng quyền tải về của khách cho từng task")
public class ClientDownloadController {

    private final ClientDownloadGrantService clientDownloadGrantService;

    @PostMapping("/api/v1/review/tasks/{taskId}/client-download")
    @Operation(summary = "Mở hoặc đóng quyền tải của khách cho task này (người được phép gửi việc cho khách)")
    public ResponseEntity<ApiResponse<ClientDownloadGrantResponse>> setGranted(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody Map<String, Boolean> body) {
        boolean granted = Boolean.TRUE.equals(body.get("granted"));
        return ResponseEntity.ok(ApiResponse.success(
                clientDownloadGrantService.setGranted(userId, taskId, granted)));
    }
}
