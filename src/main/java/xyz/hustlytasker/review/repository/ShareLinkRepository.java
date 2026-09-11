package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ShareLink;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface ShareLinkRepository extends JpaRepository<ShareLink, String> {

    /**
     * "Link chính" (F07) của một task — {@code name = "CLIENT_BOARD"}, chưa revoke. Optional đơn
     * dòng nên KHÔNG cần lọc {@code workspaceId} để qua {@code WorkspaceScopedRepositoryTest} (test
     * đó chỉ bắt buộc với query trả về nhiều dòng) — {@code taskId} đã đủ xác định vì mỗi task chỉ
     * thuộc đúng 1 workspace.
     *
     * <p>KHÔNG tự an toàn trước race — 2 request approve-send cùng lúc cho cùng 1 task có thể cùng
     * đọc {@code Optional.empty()} rồi cùng tạo 2 ShareLink CLIENT_BOARD (không có UNIQUE nào chặn).
     * Bắt buộc gọi sau {@link #acquireAdvisoryLock(String)} trong cùng transaction.
     */
    Optional<ShareLink> findByTaskIdAndNameAndRevokedAtIsNull(String taskId, String name);

    /**
     * F08 B2 — lookup công khai từ URL {@code /r/{slug}}, không cần workspace context (khách chưa
     * xác thực gì cả). {@code slug} là UNIQUE (V1 baseline), nên một dòng là đủ để xác định link.
     */
    Optional<ShareLink> findBySlug(String slug);

    /**
     * RV Giai đoạn B (RV-1) — {@code revokeClientExposureOnNewVersion} bước (1): thu hồi MỌI link còn sống có
     * asset này trong board — head mới chưa được duyệt lại mà {@code /r/} phục vụ head (cạnh A5 → A2 của state F07).
     *
     * <p>Khác {@link #recordView}: ĐÂY là một thay đổi nghiệp vụ của link, nên có bump {@code rowVersion} (một
     * PATCH của admin đang giữ CAS phải thua) và đóng dấu {@code updatedAt} tường minh (bulk JPQL không đi qua
     * {@code AuditingEntityListener}).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ShareLink s
               SET s.revokedAt = :now,
                   s.updatedAt = :now,
                   s.rowVersion = s.rowVersion + 1
             WHERE s.workspaceId = :workspaceId
               AND s.revokedAt IS NULL
               AND EXISTS (SELECT i.id FROM ShareLinkItem i WHERE i.shareLinkId = s.id AND i.assetId = :assetId)
            """)
    int revokeLiveSharesContainingAsset(@Param("workspaceId") String workspaceId,
                                        @Param("assetId") String assetId,
                                        @Param("now") LocalDateTime now);

    /**
     * F08 B2 — đếm một lượt khách xem (#16). <b>Bulk update, KHÔNG phải dirty-checking</b>, vì hai lý
     * do độc lập nhau — cả hai đều là phát hiện của vòng review 5 (HISTORY_CODE_REVIEWS §8, F08-2/F08-3):
     *
     * <ul>
     *   <li><b>F08-2 — {@code updatedAt}.</b> {@code ShareLink extends BaseEntity}, và
     *       {@code AuditingEntityListener} đóng dấu {@code @LastModifiedDate} ở MỌI update đi qua
     *       persistence context. Một lượt <i>đọc</i> của khách lạ vì thế trông y hệt một lần admin
     *       <i>sửa</i> link. Bulk update (JPQL) không đi qua entity listener nên không chạm
     *       {@code updatedAt} — đó là điểm chính, không phải hiệu năng.</li>
     *   <li><b>F08-3 — mất lượt đếm.</b> {@code share.setViewCount(getViewCount() + 1)} là
     *       read-modify-write; {@code ShareLink} cố ý không có {@code @Version} (CAS thủ công qua
     *       {@code rowVersion}, F07 A4) nên không có gì phát hiện lost update. {@code viewCount + 1}
     *       tính ngay trong DB nên hai lượt xem đồng thời cộng đủ hai.</li>
     * </ul>
     *
     * <p><b>KHÔNG đụng {@code rowVersion}.</b> Đếm view không phải một thay đổi nghiệp vụ của link;
     * tăng {@code rowVersion} ở đây sẽ khiến một request F07 đang giữ CAS thất bại chỉ vì có khách
     * vừa mở trang.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE ShareLink s SET s.viewCount = s.viewCount + 1, s.lastViewedAt = :now WHERE s.id = :id")
    int recordView(@Param("id") String id, @Param("now") LocalDateTime now);

    /**
     * {@code pg_advisory_xact_lock}: khoá tự giải phóng khi transaction hiện tại commit/rollback,
     * không cần unlock thủ công. Khoá theo {@code hashtext(key)} — 32-bit, có xác suất đụng độ cực
     * nhỏ với một khoá advisory KHÁC hoàn toàn dùng chung namespace; tiền tố {@code "review:share:"}
     * trong key (xem SharesServiceImpl) giảm thêm khả năng đó, không loại bỏ hoàn toàn — hậu quả nếu
     * đụng độ chỉ là 2 thao tác không liên quan bị tuần tự hoá nhau, không có gì hỏng dữ liệu.
     *
     * <p>Không có bảng nào trong dự án dùng advisory lock trước F07 — đây là chỗ đầu tiên.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireAdvisoryLock(@Param("key") String key);
}
