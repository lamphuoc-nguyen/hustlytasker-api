package xyz.hustlytasker.billing.service;

import xyz.hustlytasker.billing.dto.request.CreateRedemptionCodeRequest;
import xyz.hustlytasker.billing.dto.request.OverrideRequest;
import xyz.hustlytasker.billing.dto.response.GatewayTransactionResponse;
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
}
