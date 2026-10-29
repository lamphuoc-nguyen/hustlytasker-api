package xyz.hustlytasker.billing.service;

import xyz.hustlytasker.billing.dto.request.CheckoutRequest;
import xyz.hustlytasker.billing.dto.request.StartTrialRequest;
import xyz.hustlytasker.billing.dto.response.CheckoutResponse;
import xyz.hustlytasker.billing.dto.response.EntitlementsResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionEventResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionResponse;

import java.util.List;
import java.util.Optional;

/**
 * §3 luồng phía NGƯỜI DÙNG. Mọi thao tác đổi gói/tiền yêu cầu {@code ProfileRole.OWNER} trên profile (D2 mục 1 —
 * OWNER, không phải ADMIN; CLIENT tuyệt đối không lọt); đọc quyền dùng chỉ cần là thành viên (USER).
 * Thành viên pool KHÔNG phải chủ gói: họ đọc được entitlements nhưng không thấy/không đổi được thuê bao.
 */
public interface SubscriptionService {

    EntitlementsResponse getEntitlements(String userId, String profileId);

    /** E: đã dùng bao nhiêu cạnh trần (mọi thành viên). */
    xyz.hustlytasker.billing.dto.response.UsageResponse getUsage(String userId, String profileId);

    /** Thuê bao mà profile này SỞ HỮU. Thành viên pool nhận {@code BILLING_SUBSCRIPTION_NOT_FOUND}. */
    SubscriptionResponse getOwnedSubscription(String userId, String profileId);

    /** D3.1/D3.2: dùng thử trên gói đã chọn, không thẻ. Profile đã có gói/đang trong pool ⇒ 1269. */
    SubscriptionResponse startTrial(String userId, String profileId, StartTrialRequest request);

    /** §3.2: tạo/đổi PENDING + phiên checkout ở cổng. ACTIVE có id bên cổng thì dùng {@link #changePlan}. */
    CheckoutResponse createCheckout(String userId, String profileId, CheckoutRequest request);

    /** D9: lên gói = proration ngay + quyền mới ngay; xuống gói = áp cuối kỳ, không hoàn tiền. */
    SubscriptionResponse changePlan(String userId, String profileId, CheckoutRequest request);

    /** D9: huỷ hiệu lực CUỐI KỲ — khách dùng nốt kỳ đã trả, rồi GRACE (D6). */
    SubscriptionResponse cancel(String userId, String profileId);

    /**
     * E2E_BILLING_FIX C5/C8 (bảng §0.1) — "Tiếp tục gói": gỡ lịch huỷ khi còn trong kỳ. Không thu tiền, không đổi ngày gia hạn.
     * Thuê bao Paddle đã huỷ hẳn / đã hết hạn / không chờ huỷ ⇒ 1635.
     */
    SubscriptionResponse resume(String userId, String profileId);

    /** Q-A2-2: nhập gift/trial code. Một mã lỗi chung cho mọi lý do code hỏng (chặn dò). */
    SubscriptionResponse redeemCode(String userId, String profileId, String rawCode);

    /** Q-A2-3: gắn một profile khác (caller cũng là OWNER của nó) vào pool 1/3/5. */
    void addPoolMember(String userId, String ownerProfileId, String memberProfileId);

    void removePoolMember(String userId, String ownerProfileId, String memberProfileId);

    List<SubscriptionEventResponse> listEvents(String userId, String profileId, int limit);

    Optional<String> customerPortalUrl(String userId, String profileId);
}
