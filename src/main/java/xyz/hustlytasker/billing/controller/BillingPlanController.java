package xyz.hustlytasker.billing.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.billing.dto.response.PlanResponse;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.common.dto.response.ApiResponse;

import java.util.List;

/**
 * §3.1 — bảng giá. Hiện yêu cầu đăng nhập (không đụng {@code SecurityConfig} ở Giai đoạn D); landing công khai
 * lấy giá từ file tĩnh của FE. Mở public là một quyết định riêng (thêm vào publicPaths), ghi ở Giai đoạn G.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Billing · Plans", description = "F17: danh mục gói (3 hàng, seed V17)")
public class BillingPlanController {

    private final PlanRepository planRepository;

    @GetMapping("/api/v1/billing/plans")
    @Operation(summary = "§3.1 xem gói + giá")
    public ResponseEntity<ApiResponse<List<PlanResponse>>> listPlans() {
        return ResponseEntity.ok(ApiResponse.success(
                planRepository.findAllByOrderBySortOrderAsc().stream().map(PlanResponse::from).toList()));
    }
}
