package xyz.hustlytasker.finance.service;

import xyz.hustlytasker.finance.dto.request.BillingProfileRequest;
import xyz.hustlytasker.finance.dto.response.BillingProfileResponse;

import java.util.List;

/** F14 msg#11-13 {@code getBillingProfiles} + CRUD (D8, không sequence coverage — checklist §1 D8). */
public interface BillingProfileService {

    List<BillingProfileResponse> getBillingProfiles(String callerUserId, String workspaceId);

    BillingProfileResponse createBillingProfile(String callerUserId, String workspaceId,
                                                 BillingProfileRequest request);

    BillingProfileResponse updateBillingProfile(String callerUserId, String workspaceId, String billingProfileId,
                                                 BillingProfileRequest request);

    void deleteBillingProfile(String callerUserId, String workspaceId, String billingProfileId);
}
