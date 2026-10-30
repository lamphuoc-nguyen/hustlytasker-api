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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.dto.request.CheckoutRequest;
import xyz.hustlytasker.billing.dto.request.PoolMemberRequest;
import xyz.hustlytasker.billing.dto.request.RedeemCodeRequest;
import xyz.hustlytasker.billing.dto.request.StartTrialRequest;
import xyz.hustlytasker.billing.dto.response.CheckoutResponse;
import xyz.hustlytasker.billing.dto.response.EntitlementsResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionEventResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionResponse;
import xyz.hustlytasker.billing.service.SubscriptionService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.util.List;
import java.util.Map;

/**
 * F17 Giai đoạn D — luồng người dùng, scope theo {@code profileId} (D2). Phân quyền ở service
 * ({@code ProfileAccessService.verifyAccess}); rate limit ở đây trước khi chạm service, cùng khuôn
 * {@code FinanceBillingProfileController}.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Billing · Subscription", description = "F17: thuê bao của một profile — thử, checkout, đổi gói, huỷ, code, pool")
public class SubscriptionController {

    private static final String BASE = "/api/v1/profiles/{profileId}/billing";

    private final SubscriptionService subscriptionService;
    private final RateLimitService rateLimitService;

    @GetMapping(BASE + "/entitlements")
    @Operation(summary = "Hôm nay tổ chức được làm gì (mọi thành viên)")
    public ResponseEntity<ApiResponse<EntitlementsResponse>> entitlements(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.getEntitlements(userId, profileId)));
    }

    @GetMapping(BASE + "/usage")
    @Operation(summary = "E: đã dùng bao nhiêu cạnh trần (mọi thành viên)")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.billing.dto.response.UsageResponse>> usage(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.getUsage(userId, profileId)));
    }

    @GetMapping(BASE + "/subscription")
    @Operation(summary = "Thuê bao profile này sở hữu (OWNER)")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> subscription(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.getOwnedSubscription(userId, profileId)));
    }

    @PostMapping(BASE + "/trial")
    @Operation(summary = "D3.1: bắt đầu dùng thử trên gói đã chọn, không thẻ (OWNER)")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> startTrial(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody StartTrialRequest request) {
        if (!rateLimitService.isBillingCheckoutAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.startTrial(userId, profileId, request)));
    }

    @PostMapping(BASE + "/checkout")
    @Operation(summary = "§3.2: tạo phiên checkout ở cổng, trả URL redirect (OWNER)")
    public ResponseEntity<ApiResponse<CheckoutResponse>> checkout(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CheckoutRequest request) {
        if (!rateLimitService.isBillingCheckoutAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.createCheckout(userId, profileId, request)));
    }

    @PostMapping(BASE + "/change-plan")
    @Operation(summary = "D9: lên gói ngay (proration) / xuống gói cuối kỳ (OWNER)")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> changePlan(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CheckoutRequest request) {
        if (!rateLimitService.isBillingCheckoutAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.changePlan(userId, profileId, request)));
    }

    @PostMapping(BASE + "/cancel")
    @Operation(summary = "D9: huỷ, hiệu lực cuối kỳ (OWNER)")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> cancel(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId) {
        // G1 (F): huỷ gọi ra cổng (cancelSubscription) — cùng ngân sách 10/giờ với checkout/đổi gói, không phải đường miễn phí.
        if (!rateLimitService.isBillingCheckoutAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.cancel(userId, profileId)));
    }

    @PostMapping(BASE + "/resume")
    @Operation(summary = "C5: tiếp tục gói đang chờ huỷ — gỡ lịch huỷ, không thu tiền, giữ ngày gia hạn (OWNER); 1635 nếu không có gì để tiếp tục")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> resume(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId) {
        // Gọi ra cổng như cancel ⇒ cùng ngân sách 10/giờ.
        if (!rateLimitService.isBillingCheckoutAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.resume(userId, profileId)));
    }

    @PostMapping(BASE + "/redeem")
    @Operation(summary = "Q-A2-2: nhập gift/trial code (OWNER, 5/giờ)")
    public ResponseEntity<ApiResponse<SubscriptionResponse>> redeem(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody RedeemCodeRequest request) {
        if (!rateLimitService.isBillingRedeemAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.redeemCode(userId, profileId, request.code())));
    }

    @GetMapping(BASE + "/events")
    @Operation(summary = "Lịch sử chuyển trạng thái (OWNER)")
    public ResponseEntity<ApiResponse<List<SubscriptionEventResponse>>> events(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.listEvents(userId, profileId, limit)));
    }

    @PostMapping(BASE + "/pool/members")
    @Operation(summary = "Q-A2-3: gắn profile vào pool 1/3/5 (OWNER của cả hai)")
    public ResponseEntity<ApiResponse<Void>> addPoolMember(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody PoolMemberRequest request) {
        // G1 (F): gắn/gỡ pool là đường ghi có audit — cùng ngân sách checkout (10/giờ), đủ cho pool 1/3/5.
        if (!rateLimitService.isBillingCheckoutAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        subscriptionService.addPoolMember(userId, profileId, request.profileId());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @DeleteMapping(BASE + "/pool/members/{memberProfileId}")
    @Operation(summary = "Q-A2-3: gỡ profile khỏi pool (OWNER)")
    public ResponseEntity<ApiResponse<Void>> removePoolMember(
            @PathVariable String profileId, @PathVariable String memberProfileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        if (!rateLimitService.isBillingCheckoutAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        subscriptionService.removePoolMember(userId, profileId, memberProfileId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping(BASE + "/portal-url")
    @Operation(summary = "URL customer portal của cổng — đổi thẻ, hoá đơn, tự huỷ (OWNER); null nếu chưa có id bên cổng")
    public ResponseEntity<ApiResponse<Map<String, String>>> portalUrl(
            @PathVariable String profileId, @AuthenticationPrincipal(expression = "id") String userId) {
        String url = subscriptionService.customerPortalUrl(userId, profileId).orElse(null);
        Map<String, String> body = new java.util.HashMap<>();
        body.put("url", url);
        return ResponseEntity.ok(ApiResponse.success(body));
    }
}
