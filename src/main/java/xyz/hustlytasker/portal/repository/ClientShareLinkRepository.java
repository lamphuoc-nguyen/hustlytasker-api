package xyz.hustlytasker.portal.repository;

import java.util.Collection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.portal.entity.ClientShareLink;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * F09 Giai đoạn B · tra cứu token cổng portal.
 *
 * <p><b>Không có method nào trả về nhiều dòng</b>, nên {@code WorkspaceScopedRepositoryTest} không áp dụng
 * ở đây — và kể cả khi có, {@code ClientShareLink} không mang {@code workspaceId}: phạm vi của một link
 * suy ra lúc chạy từ ({@code profileId}, {@code clientId}), chính là {@code ShareLinkScope} của msg#6-7.
 */
@Repository
public interface ClientShareLinkRepository extends JpaRepository<ClientShareLink, String> {

    /**
     * msg#3 — tra token bằng sha256 của nó. {@code tokenHash} UNIQUE toàn cục nên tra một phát là đủ;
     * KHÔNG namespace theo client như F08 A7 vì ở đây token chính là toàn bộ danh tính người gọi, không
     * có khoá thứ hai nào để namespace theo (khách chỉ mở một URL, họ không nhập client id).
     *
     * <p>Cố ý <b>không</b> lọc {@code revokedAt}/{@code expiresAt} trong câu query: cả hai đều dẫn tới
     * cùng một {@code PORTAL_LINK_UNAVAILABLE} như "không tìm thấy", và gộp chúng vào {@code WHERE} sẽ
     * làm tầng service không phân biệt được "token sai" với "token đúng nhưng hết hạn" khi ghi log chẩn
     * đoán. Việc gộp diễn ra ở tầng phản hồi, không ở tầng truy vấn.
     */
    Optional<ClientShareLink> findByTokenHash(String tokenHash);

    /**
     * msg#2 {@code recordAccess} — đếm lượt truy cập bằng bulk update, KHÔNG phải setter + {@code save()}.
     *
     * <p>Đúng bài học F08-2/F08-3 đã trả giá ở {@code ShareLinkRepository.recordView}: một lượt khách mở
     * trang không được đóng dấu {@code updatedAt} như thể admin vừa sửa link, và {@code accessCount}
     * không được đọc-rồi-ghi (lost update khi hai tab cùng mở). Ở đây còn dễ hơn F08 vì
     * {@code ClientShareLink} không kế thừa {@code BaseEntity} nên không có {@code updatedAt} để hỏng —
     * nhưng vẫn dùng bulk update cho vế lost-update.
     *
     * <p><b>{@code @Transactional} nằm ở ĐÂY, trên chính câu query</b>, không ở vòng gọi — đúng khuôn
     * {@code ShareLinkRepository.recordView} của F08 và {@code TaskRepository.casUpdateStatus} của F04.
     * Người gọi ({@code resolveShareToken}) cố ý KHÔNG có transaction, vì ba trên bốn nhánh của nó không
     * ghi gì và mở write transaction cho một {@code GET} ẩn danh là F08-3. Đặt annotation ở đây là cách
     * duy nhất để câu {@code @Modifying} có transaction mà không kéo cả cổng vào theo — và cũng tránh
     * bẫy tự-gọi (self-invocation) làm proxy AOP của Spring không bao giờ chạy, vốn là lỗi #3 của F06:
     * cron chạy xanh suốt mà không dọn được gì.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ClientShareLink l SET l.accessCount = l.accessCount + 1, l.lastAccessedAt = :now "
            + "WHERE l.id = :id")
    int recordAccess(@Param("id") String id, @Param("now") LocalDateTime now);

    // ---- D3 — OTP notifyEmail*, cùng khuôn PIN của F08 D2 nhưng KHÔNG có cột đếm attempts (bảng này
    // không có cột nào tương đương GuestEmailVerification.attempts — xem javadoc
    // ClientNotifySubscriptionServiceImpl về việc chặn vét cạn dời hẳn sang Redis vì lý do đó). Bulk
    // update, cùng lý do recordAccess ở trên: đây không phải một lượt "sửa" link theo nghĩa admin.

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ClientShareLink l SET l.notifyEmailPending = :pendingEmail, "
            + "l.notifyEmailCodeHash = :codeHash, l.notifyEmailCodeExpiresAt = :expiresAt WHERE l.id = :id")
    int requestNotifyPin(@Param("id") String id,
                          @Param("pendingEmail") String pendingEmail,
                          @Param("codeHash") String codeHash,
                          @Param("expiresAt") LocalDateTime expiresAt);

    /**
     * Xác minh THÀNH CÔNG — CAS theo {@code codeHash} hiện tại: nếu ai đó xin mã mới hoặc đã xác minh
     * xong giữa lúc đọc và lúc ghi, {@code codeHash} đã đổi và câu này trả về 0 dòng thay vì âm thầm
     * đóng dấu verified cho một mã đã chết. {@code notifyEmailUnsubToken} chỉ sinh MỘT LẦN — giữ
     * nguyên nếu đã có (khách xác minh lại một email khác dùng lại cùng link huỷ đăng ký).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ClientShareLink l SET l.notifyEmail = l.notifyEmailPending, l.notifyEmailVerifiedAt = :now, "
            + "l.notifyEmailPending = null, l.notifyEmailCodeHash = null, l.notifyEmailCodeExpiresAt = null, "
            + "l.notifyEmailUnsubToken = COALESCE(l.notifyEmailUnsubToken, :newUnsubToken) "
            + "WHERE l.id = :id AND l.notifyEmailCodeHash = :expectedCodeHash")
    int markNotifyEmailVerified(@Param("id") String id,
                                 @Param("now") LocalDateTime now,
                                 @Param("newUnsubToken") String newUnsubToken,
                                 @Param("expectedCodeHash") String expectedCodeHash);

    /**
     * KHÔNG xoá {@code notifyEmail} — chỉ gỡ {@code notifyEmailVerifiedAt}. Bảng này giữ ĐÚNG MỘT dòng
     * cho mỗi link (khác {@code GuestSubscription} của F08, một bảng nhiều dòng có cột
     * {@code unsubscribedAt} riêng cho từng đăng ký), nên xoá luôn {@code notifyEmail} sẽ làm
     * {@code previewUnsubscribe} sau đó không còn gì để hiện lại cho khách xem "bạn vừa huỷ đăng ký
     * email nào". "Đã huỷ" ở đây nghĩa là {@code notifyEmailVerifiedAt == null}.
     */
    @xyz.hustlytasker.common.repository.CrossProfileQuery("OC D10 — khách bấm link huỷ đăng ký trong email: danh tính DUY NHẤT là "
            + "notifyEmailUnsubToken (bí mật, unique), khách không biết profile nào để lọc; token khớp đúng một hàng.")
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ClientShareLink l SET l.notifyEmailVerifiedAt = null WHERE l.notifyEmailUnsubToken = :unsubToken")
    int unsubscribeNotifyEmail(@Param("unsubToken") String unsubToken);

    Optional<ClientShareLink> findByNotifyEmailUnsubToken(String unsubToken);

    // ---- F15 D1 (2026-09-01) — admin-facing read/write cho ClientShareLinkAdminService.

    /**
     * msg#36 — "chống cross-profile": tra theo CẢ HAI khoá, không chỉ {@code id}, để một admin của profile
     * A không thể thu hồi/xem link thuộc profile B dù biết đúng id (IDOR). Cùng hình dạng
     * {@code ClientRepository.findByIdAndProfileId} của F04.
     */
    Optional<ClientShareLink> findByIdAndProfileId(String id, String profileId);

    /** msg#34 — liệt kê link của một client trong đúng profile, mới nhất trước cho admin dễ quét. */
    List<ClientShareLink> findByClientIdAndProfileIdOrderByCreatedAtDesc(Integer clientId, String profileId);

    /** F17 E (PortalClientUsagePort): khách có ít nhất một link chưa thu hồi, distinct theo clientId. */
    @Query("SELECT COUNT(DISTINCT l.clientId) FROM ClientShareLink l WHERE l.profileId IN :profileIds AND l.revokedAt IS NULL")
    long countActivePortalClients(@Param("profileIds") Collection<String> profileIds);
}
