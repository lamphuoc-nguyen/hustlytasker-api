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
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.CreatePricingRuleRequest;
import xyz.hustlytasker.task.dto.request.PricingQuoteRequest;
import xyz.hustlytasker.task.dto.request.UpdatePricingRuleRequest;
import xyz.hustlytasker.task.dto.response.PricingQuoteResponse;
import xyz.hustlytasker.task.dto.response.PricingRuleResponse;
import xyz.hustlytasker.task.service.PricingRuleService;

import java.util.List;

/** AF G2 + G3 (N48 (4)) — bảng giá của màn Velox. Xem {@link PricingRuleService} cho luật quyền/gate. */
@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/pricing-rules")
@RequiredArgsConstructor
@Tag(name = "Pricing Rule API", description = "Bảng giá theo độ dài video cho màn tạo task nhanh (Velox)")
public class PricingRuleController {

    private final PricingRuleService pricingRuleService;

    @GetMapping
    @Operation(summary = "Danh sách bảng giá (MEMBER+; non-admin chỉ thấy các khoá VND của config)")
    public ResponseEntity<ApiResponse<List<PricingRuleResponse>>> list(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(pricingRuleService.list(userId, workspaceId)));
    }

    @PostMapping
    @Operation(summary = "Tạo bảng giá (ADMIN+, gói có VELOX; config validate theo ruleType — flat · per_minute · tiered_duration)")
    public ResponseEntity<ApiResponse<PricingRuleResponse>> create(
            @PathVariable String workspaceId,
            @Valid @RequestBody CreatePricingRuleRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(pricingRuleService.create(userId, workspaceId, request)));
    }

    @PatchMapping("/{ruleId}")
    @Operation(summary = "Sửa bảng giá — MERGE theo khoá có mặt; đổi ruleType phải gửi kèm config (ADMIN+, gói có VELOX)")
    public ResponseEntity<ApiResponse<PricingRuleResponse>> update(
            @PathVariable String workspaceId,
            @PathVariable String ruleId,
            @Valid @RequestBody UpdatePricingRuleRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(pricingRuleService.update(userId, workspaceId, ruleId, request)));
    }

    @DeleteMapping("/{ruleId}")
    @Operation(summary = "Xoá bảng giá (xoá cứng; ADMIN+, gói có VELOX)")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable String workspaceId,
            @PathVariable String ruleId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        pricingRuleService.delete(userId, workspaceId, ruleId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{ruleId}/default")
    @Operation(summary = "Đặt làm bảng giá mặc định của workspace — một default mỗi workspace (ADMIN+, gói có VELOX)")
    public ResponseEntity<ApiResponse<PricingRuleResponse>> setDefault(
            @PathVariable String workspaceId,
            @PathVariable String ruleId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(pricingRuleService.setDefault(userId, workspaceId, ruleId)));
    }

    @PostMapping("/quote")
    @Operation(summary = "Tính giá từ bảng giá + độ dài video (MEMBER+, gói có VELOX; non-admin không nhận priceUSD). "
            + "ruleId vắng ⇒ chọn rule của clientId hoặc rule chung, mặc định trước; data: null = chưa có rule")
    public ResponseEntity<ApiResponse<PricingQuoteResponse>> quote(
            @PathVariable String workspaceId,
            @Valid @RequestBody PricingQuoteRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(pricingRuleService.quote(userId, workspaceId, request)));
    }
}
