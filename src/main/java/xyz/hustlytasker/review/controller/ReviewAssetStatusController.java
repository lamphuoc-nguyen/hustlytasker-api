package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.request.SetAssetStatusRequest;
import xyz.hustlytasker.review.dto.response.AssetStatusResponse;
import xyz.hustlytasker.review.dto.response.StatusHistoryEntryResponse;
import xyz.hustlytasker.review.service.ReviewAssetStatusService;

import java.util.List;

/** RV C3 + C7 — status gắn trên asset và lịch sử của nó. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Asset Status API", description = "RV: status của asset (F07 StatusService) + lịch sử trạng thái")
public class ReviewAssetStatusController {

    private final ReviewAssetStatusService assetStatusService;

    @GetMapping("/api/v1/review/statuses")
    @Operation(summary = "RV C3: các status Task gắn được lên asset, theo thứ tự khai báo của TaskStatusCatalog.")
    public ResponseEntity<ApiResponse<List<String>>> listStatusOptions() {
        return ResponseEntity.ok(ApiResponse.success(assetStatusService.listStatusOptions()));
    }

    @PutMapping("/api/v1/review/assets/{assetId}/status")
    @Operation(summary = "RV C3: đặt/bỏ status của asset. Mọi thành viên workspace. 'Hoàn tất' là điều kiện của "
            + "confirm-complete; endpoint KHÔNG đổi Task. expectedRowVersion tuỳ chọn (CAS).")
    public ResponseEntity<ApiResponse<AssetStatusResponse>> setAssetStatus(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId,
            @Valid @RequestBody SetAssetStatusRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(assetStatusService.setAssetStatus(userId, assetId, request)));
    }

    @GetMapping("/api/v1/review/assets/{assetId}/status-history")
    @Operation(summary = "RV C7 + spec v2 §14: lịch sử của asset trong trình phát — gửi khách, khách duyệt/yêu cầu sửa, đổi "
            + "status asset, xác nhận Hoàn tất, và (type TASK_STATUS) các dòng lịch sử trạng thái của task cho asset này "
            + "với đủ trường v2 như GET /tasks/{id}/status-history. Cũ nhất trước.")
    public ResponseEntity<ApiResponse<List<StatusHistoryEntryResponse>>> getStatusHistory(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId
    ) {
        return ResponseEntity.ok(ApiResponse.success(assetStatusService.getStatusHistory(userId, assetId)));
    }
}
