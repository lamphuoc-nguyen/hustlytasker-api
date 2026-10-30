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
 *
 * <p><b>N82 (đợt rà SQL 2026-10-29) — đếm dưới khoá.</b> Mọi {@code assert*} (trừ {@link #getUsage} và
 * {@link #checkCanStore}) lấy {@code pg_advisory_xact_lock} theo (loại trần, pool) TRƯỚC khi đếm, chỉ khi enforcement đã
 * bật, và chỉ chạy trong transaction của caller ({@code MANDATORY}): khoá phải sống tới lúc caller insert dòng tiêu suất
 * rồi commit, nếu không lượt thứ hai vẫn đếm trước khi lượt đầu commit. Pool = {@code subscriptionId} khi profile thuộc
 * một gói, ngược lại là chính {@code profileId}.
 *
 * <p>Thứ tự khoá: caller lấy khoá dòng/khoá cây của mình TRƯỚC, khoá trần SAU CÙNG; sau khoá trần chỉ còn insert/update
 * dòng caller đã khoá hoặc vừa tạo. Ngược lại (khoá trần rồi mới khoá asset/thư mục) sẽ deadlock với đường copy, vốn khoá
 * asset nguồn trước rồi mới tới cổng dung lượng.
 *
 * <p>N83: cổng trần không tự rollback transaction của caller ({@code noRollbackFor = AppException}) — nó không ghi gì, nên lỗi
 * trần chỉ là câu trả lời; caller tự quyết theo luật rollback của mình. Nếu không, lỗi ném từ proxy đánh dấu transaction
 * rollback-only và {@code complete} của HQ / project file không commit được dòng {@code FAILED}.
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

    /**
     * N82: cùng phép so với {@link #assertCanStore} nhưng KHÔNG khoá và không cần transaction ghi — kiểm sơ bộ để báo lỗi sớm
     * (initiate ảnh đính kèm chỉ có số khai, trước khi copy một file lớn). Không thay được {@link #assertCanStore} ở chỗ ghi thật.
     */
    void checkCanStore(String profileId, long incomingBytes);

    void assertCanIssueInvoice(String profileId);

    void assertCanAddPortalClient(String profileId);

    UsageResponse getUsage(String profileId);
}
