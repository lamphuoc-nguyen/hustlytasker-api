package xyz.hustlytasker.tenant.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.service.CrossTeamAccessService;

@RestController
@RequestMapping("/api/v1/cross-team-requests")
@RequiredArgsConstructor
@Tag(name = "Cross-team Access API", description = "Duyệt/từ chối yêu cầu truy cập chéo Profile (E2/E3)")
public class CrossTeamRequestController {

    private final CrossTeamAccessService crossTeamAccessService;

    @PostMapping("/{requestId}/approve")
    @Operation(summary = "E2: Duyệt cross-team request — chỉ OWNER/ADMIN của Profile đích (không phải Profile gốc của người gửi)")
    public ResponseEntity<ApiResponse<Void>> approve(
            @PathVariable String requestId,
            @AuthenticationPrincipal(expression = "id") String approverId
    ) {
        crossTeamAccessService.approveCrossTeamAccess(approverId, requestId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{requestId}/reject")
    @Operation(summary = "E3: Từ chối cross-team request — cùng quyền E2")
    public ResponseEntity<ApiResponse<Void>> reject(
            @PathVariable String requestId,
            @AuthenticationPrincipal(expression = "id") String approverId
    ) {
        crossTeamAccessService.rejectCrossTeamAccess(approverId, requestId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
