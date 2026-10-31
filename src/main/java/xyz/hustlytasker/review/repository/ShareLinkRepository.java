package xyz.hustlytasker.review.repository;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ShareLink;

import java.time.LocalDateTime;
import java.util.List;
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
     * Spec v2 §9.4 (W3 fix): the task's non-revoked links of this name, newest first — expired ones included (the caller
     * decides). One by construction; a list so that a second one (an old row revived before un-revoking a task's link was
     * refused) can never turn every send of the task into a 500: the send keeps the newest and revokes the rest.
     */
    /** N112: every live link of a task, whatever its name. Links from the old system carry no CLIENT_BOARD name. */
    List<ShareLink> findByWorkspaceIdAndTaskIdAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(String workspaceId, String taskId);

    List<ShareLink> findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(String workspaceId,
                                                                                                 String taskId,
                                                                                                 String name);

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
     * Spec v2 V7 (§7.5, §9.1 step 4, AC13): a new cut while the task is with the client revokes the task's client link
     * itself — the task's live shares ({@code taskId}, i.e. its CLIENT_BOARD, which may hold OTHER outputs that the new
     * cut does not touch) — as well as every live link holding this cut. Same bookkeeping as
     * {@link #revokeLiveSharesContainingAsset}.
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
               AND (s.taskId = :taskId
                    OR EXISTS (SELECT i.id FROM ShareLinkItem i WHERE i.shareLinkId = s.id AND i.assetId = :assetId))
            """)
    int revokeLiveSharesOfTaskOrContainingAsset(@Param("workspaceId") String workspaceId,
                                                @Param("taskId") String taskId,
                                                @Param("assetId") String assetId,
                                                @Param("now") LocalDateTime now);

    /**
     * Spec v2 11-12 (W5 review fix): does the task have a REVOKED link of this name (its CLIENT_BOARD) that holds
     * {@code assetId} — i.e. was the link V7 just killed for a new cut of a task that is not (or no longer) with the
     * client the CLIENT's link (a legacy one copied before sending, or a closed task's), rather than a staff share?
     */
    @Query("""
            SELECT COUNT(s) > 0 FROM ShareLink s
             WHERE s.workspaceId = :workspaceId
               AND s.taskId = :taskId
               AND s.name = :name
               AND s.revokedAt IS NOT NULL
               AND EXISTS (SELECT i.id FROM ShareLinkItem i WHERE i.shareLinkId = s.id AND i.assetId = :assetId)
            """)
    boolean existsRevokedTaskLinkHoldingAsset(@Param("workspaceId") String workspaceId,
                                              @Param("taskId") String taskId,
                                              @Param("name") String name,
                                              @Param("assetId") String assetId);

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

    /**
     * RV F2 — danh sách link của một workspace, keyset {@code (createdAt DESC, id DESC)} cùng khuôn
     * {@code ReviewAssetRepository.findTrashAfter}. Trang đầu truyền {@code cursorCreatedAt = null}.
     *
     * <p>Trạng thái tính ngay trong câu query từ {@code revokedAt}/{@code expiresAt} — không có cột trạng thái nào lưu riêng,
     * đúng cách {@code GuestShareGateServiceImpl.requireShare} tính — nên "gia hạn link đã hết hạn" là đủ để nó sống lại ở cả
     * hai phía. Ba cờ {@code include*} thay cho một enum để JPQL không phải so chuỗi.
     *
     * <p><b>Không có {@code :param IS NULL} nào trong câu này — cố ý.</b> Postgres không suy được kiểu của một tham số null
     * chỉ xuất hiện trong {@code IS NULL} ({@code could not determine data type of parameter $9} — bắt được bằng test, lượt
     * đầu của F2), nên tuỳ chọn "không lọc" / "trang đầu" đi bằng cờ boolean {@code filterByAsset}/{@code afterCursor}, còn
     * {@code assetId}/{@code cursorCreatedAt}/{@code cursorId} luôn được truyền giá trị không-null (caller đưa giá trị giữ
     * chỗ khi cờ tắt). P6 tránh cùng bẫy bằng hai query {@code findTrashFirstPage}/{@code findTrashAfter}.
     */
    @Query("""
            SELECT s FROM ShareLink s
             WHERE s.workspaceId = :workspaceId
               AND (
                    (:includeLive = true AND s.revokedAt IS NULL AND (s.expiresAt IS NULL OR s.expiresAt > :now))
                 OR (:includeRevoked = true AND s.revokedAt IS NOT NULL)
                 OR (:includeExpired = true AND s.revokedAt IS NULL AND s.expiresAt IS NOT NULL AND s.expiresAt <= :now)
               )
               AND (:filterByAsset = false
                    OR EXISTS (SELECT i.id FROM ShareLinkItem i WHERE i.shareLinkId = s.id AND i.assetId = :assetId))
               AND (:afterCursor = false
                    OR s.createdAt < :cursorCreatedAt
                    OR (s.createdAt = :cursorCreatedAt AND s.id < :cursorId))
             ORDER BY s.createdAt DESC, s.id DESC
            """)
    List<ShareLink> findPageForWorkspace(@Param("workspaceId") String workspaceId,
                                         @Param("includeLive") boolean includeLive,
                                         @Param("includeRevoked") boolean includeRevoked,
                                         @Param("includeExpired") boolean includeExpired,
                                         @Param("now") LocalDateTime now,
                                         @Param("filterByAsset") boolean filterByAsset,
                                         @Param("assetId") String assetId,
                                         @Param("afterCursor") boolean afterCursor,
                                         @Param("cursorCreatedAt") LocalDateTime cursorCreatedAt,
                                         @Param("cursorId") String cursorId,
                                         Limit limit);

    /**
     * RV F4 — PATCH bằng MỘT câu UPDATE có điều kiện {@code rowVersion} (CAS thủ công, khuôn
     * {@code ReviewAssetRepository.casSetStatus}): service nạp link, so {@code expectedRowVersion} của client (nếu có) với bản
     * đã nạp, rồi ghi toàn bộ cột sửa được với {@code rowVersion} vừa nạp làm điều kiện — hai PATCH đồng thời thì đúng một
     * cái thắng, cái kia 0 dòng ⇒ 1310. {@code updatedAt} đóng dấu tường minh (bulk JPQL không qua
     * {@code AuditingEntityListener}).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ShareLink s
               SET s.name = :name,
                   s.allowComments = :allowComments,
                   s.allowDownload = :allowDownload,
                   s.downloadOnlyWhenApproved = :downloadOnlyWhenApproved,
                   s.showAllVersions = :showAllVersions,
                   s.passwordHash = :passwordHash,
                   s.expiresAt = :expiresAt,
                   s.updatedAt = :now,
                   s.rowVersion = s.rowVersion + 1
             WHERE s.id = :id
               AND s.rowVersion = :expectedRowVersion
            """)
    int casUpdateSettings(@Param("id") String id,
                          @Param("expectedRowVersion") int expectedRowVersion,
                          @Param("name") String name,
                          @Param("allowComments") boolean allowComments,
                          @Param("allowDownload") boolean allowDownload,
                          @Param("downloadOnlyWhenApproved") boolean downloadOnlyWhenApproved,
                          @Param("showAllVersions") boolean showAllVersions,
                          @Param("passwordHash") String passwordHash,
                          @Param("expiresAt") LocalDateTime expiresAt,
                          @Param("now") LocalDateTime now);

    /**
     * RV F5 — kill-switch theo diagram F07 {@code setShareRevoked(id, revoked)}: {@code revokedAt} null là mở lại. Cùng luật
     * {@link #revokeLiveSharesContainingAsset}: đây là thay đổi nghiệp vụ ⇒ bump {@code rowVersion} + {@code updatedAt}.
     * Không điều kiện {@code rowVersion} — kill-switch phải luôn bấm được, kể cả khi ai đó đang sửa link.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ShareLink s
               SET s.revokedAt = :revokedAt,
                   s.updatedAt = :now,
                   s.rowVersion = s.rowVersion + 1
             WHERE s.id = :id
            """)
    int setRevoked(@Param("id") String id,
                   @Param("revokedAt") LocalDateTime revokedAt,
                   @Param("now") LocalDateTime now);

    /**
     * Spec v2 §9.4 / R5 (W4, {@code task.util.ClientLinkLookup}): the task has a link of this name that the client can open
     * right now — not revoked (by V7 or by hand), not expired. Same reading of "expired" as the {@code /r/} gate
     * ({@code GuestShareGateServiceImpl}: an {@code expiresAt} in the past).
     */
    @Query("""
            SELECT count(s) > 0 FROM ShareLink s
             WHERE s.workspaceId = :workspaceId
               AND s.taskId = :taskId
               AND s.name = :name
               AND s.revokedAt IS NULL
               AND (s.expiresAt IS NULL OR s.expiresAt >= :now)
            """)
    boolean existsLiveTaskShare(@Param("workspaceId") String workspaceId,
                                @Param("taskId") String taskId,
                                @Param("name") String name,
                                @Param("now") LocalDateTime now);
}
