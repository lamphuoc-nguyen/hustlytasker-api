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
import xyz.hustlytasker.task.dto.response.ProductionAnalyticsResponse;
import xyz.hustlytasker.task.service.ProductionAnalyticsService;

import java.time.LocalDate;

@RestController
@RequiredArgsConstructor
@Tag(name = "Production Analytics API", description = "Velox — số liệu sản xuất của workspace (task, đúng hạn, chờ duyệt, pipeline, khối lượng)")
public class ProductionAnalyticsController {

    private final ProductionAnalyticsService productionAnalyticsService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/production-analytics")
    @Operation(summary = "Số liệu sản xuất (ADMIN+). from/to (yyyy-MM-dd) lọc theo hạn chót — task không hạn thì theo ngày tạo; "
            + "assigneeId; clientId (brand gồm cả campaign con). Task huỷ/lưu trữ không tính")
    public ResponseEntity<ApiResponse<ProductionAnalyticsResponse>> get(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String assigneeId,
            @RequestParam(required = false) Integer clientId) {
        return ResponseEntity.ok(ApiResponse.success(
                productionAnalyticsService.get(userId, workspaceId, from, to, assigneeId, clientId)));
    }
}
