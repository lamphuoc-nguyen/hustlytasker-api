package xyz.hustlytasker.billing.service;

import xyz.hustlytasker.billing.dto.response.UsageResponse;

/**
 * D4a (chốt 2026-09-09): quota = TỒN KHO (ghế, dung lượng, khách portal, số profile trong pool) cộng đúng MỘT
 * bộ đếm theo tháng dương lịch (hoá đơn). Không đo phút video. D4b: guard TƯỜNG MINH gọi từ service của module
 * sở hữu đường ghi — không interceptor. Mọi trần đọc qua {@link EntitlementsService} (đã áp override, đã áp
 * {@code (plan, status)} cho dung lượng khi TRIALING); trước {@code enforcement-start} mọi assert cho qua.
 *
 * <p>Nguồn số đo là ba port do module khác implement ({@link StorageUsagePort} — review, {@link InvoiceUsagePort}
 * — finance, {@link PortalClientUsagePort} — portal) vì billing không được phụ thuộc vào họ; ghế đếm thẳng qua
 * {@code tenant::repository}.
 */
public interface QuotaService {

    /** Gọi ở điểm GHẾ ĐƯỢC TIÊU (accept lời mời, cấp ProfileAccess chéo team), không phải chỗ mời. */
    void assertCanAddSeat(String profileId);

    /**
     * AF A1.6 (OPEN_ITEMS N43 (3)): đếm lại ghế của CẢ pool sau một thay đổi đã ghi trong cùng transaction (gắn profile vào
     * pool) — không "+1" như {@link #assertCanAddSeat}, vì một profile mang theo bao nhiêu ghế thì chỉ biết sau khi gộp.
     * Vượt trần ⇒ {@code BILLING_SEAT_CAP_EXCEEDED}, caller rollback.
     */
    void assertSeatsWithinLimit(String profileId);

    /** Gọi lúc khởi tạo upload với kích thước khai báo. */
    void assertCanStore(String profileId, long incomingBytes);

    void assertCanIssueInvoice(String profileId);

    void assertCanAddPortalClient(String profileId);

    UsageResponse getUsage(String profileId);
}
