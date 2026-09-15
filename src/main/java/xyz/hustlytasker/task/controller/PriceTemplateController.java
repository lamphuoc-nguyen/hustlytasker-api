package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.CreatePriceTemplateRequest;
import xyz.hustlytasker.task.dto.response.PriceTemplateResponse;
import xyz.hustlytasker.task.service.PriceTemplateService;

import java.util.List;

/** AF G4 (N48 (4)) — mẫu giá. Xem {@link PriceTemplateService}. */
@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/price-templates")
@RequiredArgsConstructor
@Tag(name = "Price Template API", description = "Mẫu giá USD/VND đặt tên để điền nhanh form tạo task")
public class PriceTemplateController {

    private final PriceTemplateService priceTemplateService;

    @GetMapping
    @Operation(summary = "Danh sách mẫu giá (MEMBER+; non-admin không thấy priceUSD)")
    public ResponseEntity<ApiResponse<List<PriceTemplateResponse>>> list(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(priceTemplateService.list(userId, workspaceId)));
    }

    @PostMapping
    @Operation(summary = "Tạo mẫu giá (ADMIN+, gói có VELOX; tối đa 15 mẫu mỗi workspace)")
    public ResponseEntity<ApiResponse<PriceTemplateResponse>> create(
            @PathVariable String workspaceId,
            @Valid @RequestBody CreatePriceTemplateRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(priceTemplateService.create(userId, workspaceId, request)));
    }

    @DeleteMapping("/{templateId}")
    @Operation(summary = "Xoá mẫu giá (xoá cứng; ADMIN+, gói có VELOX)")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable String workspaceId,
            @PathVariable String templateId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        priceTemplateService.delete(userId, workspaceId, templateId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
