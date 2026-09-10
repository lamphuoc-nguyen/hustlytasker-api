package xyz.hustlytasker.billing.service;

import xyz.hustlytasker.billing.dto.request.CreateRedemptionCodeRequest;
import xyz.hustlytasker.billing.dto.request.OverrideRequest;
import xyz.hustlytasker.billing.dto.request.PlanPricesRequest;
import xyz.hustlytasker.billing.dto.response.GatewayTransactionResponse;
import xyz.hustlytasker.billing.dto.response.PlanAdminResponse;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.dto.response.RedemptionCodeResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionResponse;

import java.util.List;

/**
 * ADMIN HỆ THỐNG ({@code UserRole.ADMIN}, guard ở service như {@code impersonate} — toàn repo không có
 * {@code @PreAuthorize}). Hai ngoại lệ có chủ ý của §4 sống ở đây: phát code (Q-A2-2) và override tay (Q-A2-4).
 */
public interface BillingAdminService {

    RedemptionCodeResponse createCode(String adminUserId, CreateRedemptionCodeRequest request);

    RedemptionCodeResponse revokeCode(String adminUserId, String codeId);

    List<RedemptionCodeResponse> listCodes(String adminUserId, int limit);

    /** Override là trần THAY THẾ; {@code until} rỗng = vĩnh viễn; {@code note} bắt buộc. */
    SubscriptionResponse grantOverride(String adminUserId, String subscriptionId, OverrideRequest request);

    SubscriptionResponse clearOverride(String adminUserId, String subscriptionId);

    SubscriptionResponse getSubscriptionOfProfile(String adminUserId, String profileId);

    /** Màn "chờ đối chiếu tay": tiền đã vào mà không khớp thuê bao nào. */
    List<GatewayTransactionResponse> listUnmatchedTransactions(String adminUserId, int limit);

    /** Bảng giá dưới góc nhìn admin: gói nào đã nối catalog, số tiền đọc về lần cuối lúc nào. */
    List<PlanAdminResponse> listPlans(String adminUserId);

    /**
     * Nối một gói với 4 dòng giá của cổng và ĐỌC SỐ TIỀN VỀ ngay trong lượt lưu (chốt 2026-09-10: admin
     * không gõ tiền). Id nào cổng không có ⇒ {@code BILLING_PRICE_NOT_FOUND}; id nào sai chu kỳ ⇒
     * {@code BILLING_PRICE_INTERVAL_MISMATCH}. Không lưu một phần: sai một id là hỏng cả lượt.
     */
    PlanAdminResponse setPlanPrices(String adminUserId, PlanCode planCode, PlanPricesRequest request);
}
