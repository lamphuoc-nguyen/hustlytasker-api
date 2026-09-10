package xyz.hustlytasker.billing.controller;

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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.dto.request.CreateRedemptionCodeRequest;
import xyz.hustlytasker.billing.dto.request.OverrideRequest;
import xyz.hustlytasker.billing.dto.request.PlanPricesRequest;
import xyz.hustlytasker.billing.dto.response.GatewayTransactionResponse;
import xyz.hustlytasker.billing.dto.response.PlanAdminResponse;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.dto.response.RedemptionCodeResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionResponse;
import xyz.hustlytasker.billing.service.BillingAdminService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.util.List;

/** ADMIN hệ thống — guard {@code UserRole.ADMIN} ở service (khuôn impersonate), rate limit ghi 60/giờ. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Billing · Admin", description = "F17: phát/thu hồi code, override tay, đối chiếu giao dịch")
public class BillingAdminController {

    private static final String BASE = "/api/v1/admin/billing";

    private final BillingAdminService adminService;
    private final RateLimitService rateLimitService;

    @PostMapping(BASE + "/codes")
    @Operation(summary = "Q-A2-2: phát gift/trial code")
    public ResponseEntity<ApiResponse<RedemptionCodeResponse>> createCode(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateRedemptionCodeRequest request) {
        requireWriteQuota(userId);
        return ResponseEntity.ok(ApiResponse.success(adminService.createCode(userId, request)));
    }

    @GetMapping(BASE + "/codes")
    @Operation(summary = "Danh sách code đã phát, mới nhất trước (limit kẹp 1..200)")
    public ResponseEntity<ApiResponse<List<RedemptionCodeResponse>>> listCodes(
            @AuthenticationPrincipal(expression = "id") String userId, @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(ApiResponse.success(adminService.listCodes(userId, limit)));
    }

    @PostMapping(BASE + "/codes/{codeId}/revoke")
    @Operation(summary = "Thu hồi code — lượt chưa dùng mất hiệu lực ngay (idempotent), thuê bao đã nhập KHÔNG bị chạm")
    public ResponseEntity<ApiResponse<RedemptionCodeResponse>> revokeCode(
            @AuthenticationPrincipal(expression = "id") String userId, @PathVariable String codeId) {
        requireWriteQuota(userId);
        return ResponseEntity.ok(ApiResponse.success(adminService.revokeCode(userId, codeId)));
    }

    @PutMapping(BASE + "/subscriptions/{subscriptionId}/override")
    @Operation(summary = "Q-A2-4: cấp override tay (trần thay thế, note bắt buộc)")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> grantOverride(
            @AuthenticationPrincipal(expression = "id") String userId, @PathVariable String subscriptionId,
            @Valid @RequestBody OverrideRequest request) {
        requireWriteQuota(userId);
        return ResponseEntity.ok(ApiResponse.success(adminService.grantOverride(userId, subscriptionId, request)));
    }

    @DeleteMapping(BASE + "/subscriptions/{subscriptionId}/override")
    @Operation(summary = "Gỡ override — trần quay về gói ngay; thuê bao chỉ sống bằng override rơi vào GRACE ngay")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> clearOverride(
            @AuthenticationPrincipal(expression = "id") String userId, @PathVariable String subscriptionId) {
        requireWriteQuota(userId);
        return ResponseEntity.ok(ApiResponse.success(adminService.clearOverride(userId, subscriptionId)));
    }

    @GetMapping(BASE + "/profiles/{profileId}/subscription")
    @Operation(summary = "Gói của một profile (qua pool — thành viên cũng resolve về gói chủ); 1268 nếu không có")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> subscriptionOfProfile(
            @AuthenticationPrincipal(expression = "id") String userId, @PathVariable String profileId) {
        return ResponseEntity.ok(ApiResponse.success(adminService.getSubscriptionOfProfile(userId, profileId)));
    }

    @GetMapping(BASE + "/transactions/unmatched")
    @Operation(summary = "Tiền đã vào mà không khớp thuê bao nào — chờ đối chiếu tay")
    public ResponseEntity<ApiResponse<List<GatewayTransactionResponse>>> unmatched(
            @AuthenticationPrincipal(expression = "id") String userId, @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(ApiResponse.success(adminService.listUnmatchedTransactions(userId, limit)));
    }

    @GetMapping(BASE + "/plans")
    @Operation(summary = "Bảng giá góc nhìn admin: id giá đã nối, số tiền đọc về lần cuối lúc nào")
    public ResponseEntity<ApiResponse<List<PlanAdminResponse>>> listPlans(
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(adminService.listPlans(userId)));
    }

    @PutMapping(BASE + "/plans/{planCode}/prices")
    @Operation(summary = "Nối gói với 4 dòng giá của cổng; SỐ TIỀN hệ thống tự đọc về, admin không nhập")
    public ResponseEntity<ApiResponse<PlanAdminResponse>> setPlanPrices(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable PlanCode planCode,
            @Valid @RequestBody PlanPricesRequest request) {
        requireWriteQuota(userId);
        return ResponseEntity.ok(ApiResponse.success(adminService.setPlanPrices(userId, planCode, request)));
    }

    private void requireWriteQuota(String userId) {
        if (!rateLimitService.isBillingAdminWriteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
