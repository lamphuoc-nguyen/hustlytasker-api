package xyz.hustlytasker.portal.service;

import org.springframework.data.domain.Page;
import xyz.hustlytasker.portal.dto.response.AuditActorResponse;
import xyz.hustlytasker.portal.dto.response.AuditLogResponse;

import java.util.List;

/**
 * P7 — đường ĐỌC nhật ký audit. Sáu method, ba cặp đối xứng, mỗi cặp một trục tenant.
 *
 * <h2>Ba method mỗi trục, không phải một (msg#3)</h2>
 * Sequence vẽ {@code Promise.all — getWorkspaceAuditLogs + getAuditLogActionTypes + getAuditLogActors}:
 * ba action song song, <b>mỗi cái tự guard</b> (msg#4). Gộp thành một method trả về cả ba sẽ làm guard
 * chạy một lần cho ba mục đích — đúng hình dạng bug mà {@code PROJECT_STATE} §2.5 mô tả (một luật enforce
 * ở một đường, bỏ ngỏ ở đường kia), chỉ là gộp trước khi kịp có đường thứ hai.
 *
 * <h2>Hai trục, hai guard KHÁC NHAU — và đó là lý do không gộp tham số tenant</h2>
 * <ul>
 *   <li>Trục workspace: {@code WorkspaceAccessService.verifyAccess(..., WorkspaceRole.ADMIN)}</li>
 *   <li>Trục profile: {@code ProfileAccessService.verifyAccess(..., ProfileRole.ADMIN)}</li>
 * </ul>
 * Một method nhận "tenantId + loại tenant" sẽ có guard phụ thuộc giá trị tham số lúc chạy. Hai method
 * riêng thì mỗi cái có đúng một guard, đọc được từ chữ ký.
 *
 * <h2>Vì sao trục profile tồn tại</h2>
 * 5 trong 15 điểm ghi audit ghi {@code workspaceId = null} vì hành động của chúng ở cấp profile
 * ({@code BillingProfile}, {@code BonusConfig}, {@code ClientShareLink}). Trước {@code V14} chúng vô hình
 * với mọi đường đọc — khoảng một phần ba vết audit không ai xem được. Xem
 * {@code HISTORY_CODE_REVIEWS.md} §13.2 (P7-2) và §13.9 (P7-9).
 *
 * <h2>KHÔNG có method ghi/sửa/xoá, ở mọi giai đoạn</h2>
 * State diagram: <i>"Đã ghi — bất biến, không update hay delete qua API"</i>. Thêm một đường sửa vào đây
 * là phá chính thứ làm nhật ký audit có giá trị.
 */
public interface AuditLogQueryService {

    /** Kẹp {@code pageSize} vào [1, 100] (msg#12). */
    int MIN_PAGE_SIZE = 1;
    int MAX_PAGE_SIZE = 100;
    /** msg#22 — client gọi lại với {@code pageSize} 25. */
    int DEFAULT_PAGE_SIZE = 25;

    /**
     * @param pageSize {@code null} ⇒ {@value #DEFAULT_PAGE_SIZE}; ngoài [1, 100] thì <b>bị KẸP, không ném
     *                 lỗi</b> — msg#12 vẽ {@code clamp}, và một trang audit không nên trả 400 vì người
     *                 dùng gõ 500 vào URL.
     * @param page     số trang từ 0; số âm bị kẹp về 0, cùng lý do.
     */
    Page<AuditLogResponse> searchWorkspaceAuditLogs(String callerUserId, String workspaceId,
                                                    AuditLogFilter filter, int page, Integer pageSize);

    List<String> getWorkspaceActionTypes(String callerUserId, String workspaceId);

    List<AuditActorResponse> getWorkspaceActors(String callerUserId, String workspaceId);

    /** Bản profile-scoped. Xem javadoc lớp về guard và về lý do trục này tồn tại. */
    Page<AuditLogResponse> searchProfileAuditLogs(String callerUserId, String profileId,
                                                  AuditLogFilter filter, int page, Integer pageSize);

    List<String> getProfileActionTypes(String callerUserId, String profileId);

    List<AuditActorResponse> getProfileActors(String callerUserId, String profileId);
}
