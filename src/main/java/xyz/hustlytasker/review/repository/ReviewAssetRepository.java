package xyz.hustlytasker.review.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.review.entity.ReviewAsset;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ReviewAssetRepository extends JpaRepository<ReviewAsset, String> {

    Optional<ReviewAsset> findByIdAndDeletedAtIsNull(String id);

    /**
     * RV C2 — guard của confirm-complete (state F07 "asset ở status Hoàn tất"): task có ít nhất một asset SỐNG đang ở
     * status duyệt ({@code "Hoàn tất"}). Một dòng là đủ; {@code workspaceId} lấy từ Task đã kiểm quyền.
     */
    Optional<ReviewAsset> findFirstByWorkspaceIdAndTaskIdAndStatusIdAndDeletedAtIsNull(
            String workspaceId, String taskId, String statusId);

    /**
     * RV C3 — đặt {@code statusId} không CAS (caller không gửi {@code expectedRowVersion} ⇒ last-write-wins).
     * {@code statusId = null} là "Bỏ trạng thái". Bump {@code rowVersion} như mọi lần ghi cột này.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.statusId = :statusId,
                   a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id
               AND a.deletedAt IS NULL
            """)
    int setStatus(@Param("id") String id, @Param("statusId") String statusId);

    /** RV C3 — như {@link #setStatus} nhưng CAS theo {@code rowVersion} trong WHERE (hệ cũ "[E2]", không đọc-rồi-ghi). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.statusId = :statusId,
                   a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id
               AND a.deletedAt IS NULL
               AND a.rowVersion = :expectedRowVersion
            """)
    int casSetStatus(@Param("id") String id,
                     @Param("statusId") String statusId,
                     @Param("expectedRowVersion") int expectedRowVersion);

    /**
     * Tra theo taskId — không phải để phục vụ luồng upload (asset target ở đó tra theo
     * folderId+name, xem {@link #findByFolderIdAndNameIgnoreCaseAndDeletedAtIsNull}), mà để trang
     * review tự tìm lại asset của một task khi mở lại (xem {@code TaskReviewAssetResponse}).
     * Một task có thể có nhiều asset (nhiều file khác tên trong cùng folder task) — mới nhất trước,
     * caller lấy phần tử đầu làm "asset đang được xem xét".
     *
     * <p>Lọc kèm {@code workspaceId} (lấy từ chính Task mà {@code loadTaskForCaller} đã verify, không
     * bao giờ từ tham số người gọi đưa lên): query trả về NHIỀU dòng nên taskId một mình là không đủ
     * — xem {@code WorkspaceScopedRepositoryTest}.
     */
    List<ReviewAsset> findByWorkspaceIdAndTaskIdAndDeletedAtIsNullOrderByCreatedAtDesc(
            String workspaceId, String taskId);

    /**
     * Khớp với unique index {@code review_asset_name_per_folder} trên
     * {@code (folderId, lower(name)) WHERE deletedAt IS NULL} (V1:3623).
     *
     * <p>Up lại một file trùng tên trong cùng folder KHÔNG phải lỗi — đó chính là ngữ nghĩa "version
     * mới của cùng một asset". Tra ở đây trước để đi đường đó, thay vì để insert va constraint.
     * Vẫn phải chịu được va constraint khi hai request đua nhau: tra rồi insert không phải atomic.
     */
    Optional<ReviewAsset> findByFolderIdAndNameIgnoreCaseAndDeletedAtIsNull(String folderId, String name);

    /**
     * Khoá bi quan hàng asset để cấp {@code ReviewVersion.versionNumber} an toàn.
     *
     * <p>{@code MAX+1} là công thức đua được, và {@code ReviewVersion_assetId_versionNumber_key} sẽ
     * bắt kẻ thua — nhưng bắt bằng constraint nghĩa là transaction đã hỏng và không retry tại chỗ
     * được (Postgres: câu lệnh lỗi làm abort cả transaction). Khoá hàng lại thì hai lần upload cùng
     * asset xếp hàng nối đuôi và không ai va constraint. Tranh chấp giới hạn trong MỘT asset.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM ReviewAsset a WHERE a.id = :id")
    Optional<ReviewAsset> findAndLockById(@Param("id") String id);

    /**
     * Trỏ asset sang version mới (bước cuối của #47). Chạy SAU khi version đã tồn tại — quan hệ vòng
     * {@code ReviewAsset.currentVersionId ↔ ReviewVersion.assetId} không cho phép thứ tự ngược lại.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.currentVersionId = :versionId,
                   a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id
            """)
    int setCurrentVersion(@Param("id") String id, @Param("versionId") String versionId);

    /**
     * A6 / FR-A04: version mới làm mất hiệu lực phê duyệt cũ, nên {@code statusId} phải được xoá —
     * nhưng CHỈ khi nó đang giữ đúng chuỗi status "đã duyệt" mà caller truyền xuống. Điều kiện nằm
     * trong WHERE chứ không phải trong Java để hai webhook đến gần nhau không ghi đè lẫn nhau.
     *
     * <p>Nhắc lại cho người đọc sau: {@code statusId} KHÔNG phải khoá ngoại, nó chứa chuỗi status của
     * Task. Toàn bộ phần GHI cột này thuộc F07, F06 chỉ được phép xoá.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.statusId = NULL,
                   a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id
               AND a.statusId = :approvedStatus
            """)
    int clearApprovedStatus(@Param("id") String id, @Param("approvedStatus") String approvedStatus);

    /**
     * F08 C4 (msg#44, {@code REVIEW_STATUS_MAP}): khách quyết định trên bản HEAD ⇒ đóng dấu chuỗi
     * status tương ứng lên asset. Đây là phần GHI cột {@code statusId} mà javadoc {@code ReviewAsset}
     * nói "thuộc F07/F08"; F06 chỉ được phép XOÁ nó ({@link #clearApprovedStatus}).
     *
     * <p>{@code IS DISTINCT FROM} chứ không phải {@code <>}: {@code statusId} nullable, và với
     * {@code <>} thì một asset đang mang NULL sẽ không bao giờ khớp WHERE — đúng đường mà mọi quyết
     * định ĐẦU TIÊN trên một asset đi qua. Điều kiện này cũng chính là tính bất biến (idempotency)
     * mà listener backup của C10 dựa vào: gọi lần thứ hai với cùng giá trị ⇒ 0 dòng, không bơm thêm
     * một nhịp {@code rowVersion} nào.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.statusId = :statusId,
                   a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id
               AND a.statusId IS DISTINCT FROM :statusId
            """)
    int applyGuestDecisionStatus(@Param("id") String id, @Param("statusId") String statusId);

    /**
     * F09 E3 — asset mà một token client portal với tới được. Thêm vào repository CỦA MODULE SỞ HỮU
     * bảng, đúng khuôn {@code TaskRepository.findPortalTasksByWorkspaceIdIn} của F09 B7, dù caller duy
     * nhất là {@code portal}.
     *
     * <p>⚠️ {@code ReviewAsset.clientId} là {@code text}, KHÔNG có FK (F09-11) — so sánh bằng CHUỖI với
     * {@code clientIds}, KHÔNG {@code CAST(... AS integer)}: cột này không có ràng buộc nào đảm bảo mọi
     * giá trị là số, và một hàng rác sẽ làm cả câu query ném lỗi SQL thay vì chỉ đơn giản không khớp.
     */
    List<ReviewAsset> findByWorkspaceIdInAndClientIdInAndDeletedAtIsNull(
            Collection<String> workspaceIds, Collection<String> clientIds);

    /**
     * F16 D9.3 / OPEN_ITEMS H18 — đếm asset đã soft-delete quá cửa sổ trash. Xem javadoc song sinh ở
     * {@code ReviewFolderRepository.countByDeletedAtIsNotNullAndDeletedAtBefore}: purge chạy theo
     * version nên cột {@code deletedAt} của asset không ai đọc, và F16 đo thay vì vá.
     */
    long countByDeletedAtIsNotNullAndDeletedAtBefore(LocalDateTime cutoff);

    /**
     * F16 D9.1 — đánh dấu asset là "có version bị purge mà việc dọn Mux/R2 sau commit đã hỏng".
     * Xem javadoc song sinh ở {@code ReviewFolderRepository.markOrphanedFromPurge}.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE ReviewAsset a SET a.orphanedFromPurge = true WHERE a.id = :id")
    int markOrphanedFromPurge(@Param("id") String id);

    // ── P6 Giai đoạn E · deleteItems + listTrash ──────────────────────────────────────────────────

    /** E1 — asset CÒN SỐNG nằm trong một mẻ folder đang bị xoá. Lọc workspace ngay trong query. */
    List<ReviewAsset> findByWorkspaceIdAndFolderIdInAndDeletedAtIsNull(
            String workspaceId, Collection<String> folderIds);

    /** E1 — nạp đúng các asset người dùng chọn, đã lọc theo workspace (chặn IDOR ngay trong query). */
    List<ReviewAsset> findByWorkspaceIdAndIdIn(String workspaceId, Collection<String> ids);

    /**
     * E3 — trang đầu của {@code listTrash} phía asset. Xem javadoc cặp tương ứng ở
     * {@code ReviewFolderRepository} cho lý do dùng {@code Limit} chứ không {@code Pageable}.
     */
    @Query("""
            SELECT a FROM ReviewAsset a
            WHERE a.workspaceId = :workspaceId AND a.deletedAt IS NOT NULL
            ORDER BY a.deletedAt DESC, a.id DESC
            """)
    List<ReviewAsset> findTrashFirstPage(@Param("workspaceId") String workspaceId, Limit limit);

    /** E3 — trang sau, keyset theo con trỏ. */
    @Query("""
            SELECT a FROM ReviewAsset a
            WHERE a.workspaceId = :workspaceId AND a.deletedAt IS NOT NULL
              AND (a.deletedAt < :cursorDeletedAt
                   OR (a.deletedAt = :cursorDeletedAt AND a.id < :cursorId))
            ORDER BY a.deletedAt DESC, a.id DESC
            """)
    List<ReviewAsset> findTrashAfter(@Param("workspaceId") String workspaceId,
                                     @Param("cursorDeletedAt") LocalDateTime cursorDeletedAt,
                                     @Param("cursorId") String cursorId,
                                     Limit limit);

    /**
     * E1 — đóng dấu thùng rác cho một mẻ asset. Cùng hợp đồng {@code ReviewFolderRepository
     * .softDeleteBatch}, kể cả điều kiện {@code workspaceId} mà {@code WorkspaceScopedRepositoryTest}
     * đòi và điều kiện {@code deletedAt IS NULL} giữ mẻ cũ khỏi bị ghi đè — xem javadoc ở đó.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.deletedAt = :now, a.deletedById = :userId, a.deleteBatchId = :batchId,
                   a.rowVersion = a.rowVersion + 1
             WHERE a.id IN :ids AND a.deletedAt IS NULL
               AND a.workspaceId = :workspaceId
            """)
    int softDeleteBatch(@Param("workspaceId") String workspaceId,
                        @Param("ids") Collection<String> ids,
                        @Param("now") LocalDateTime now,
                        @Param("userId") String userId,
                        @Param("batchId") String batchId);

    // ── P6 Giai đoạn F · restoreItems ─────────────────────────────────────────────────────────────

    /**
     * F1 — mọi hàng asset đang trong thùng rác thuộc các mẻ đã cho.
     *
     * <p>Đây là câu biến "người dùng chọn vài mục" thành "khôi phục cả mẻ" (msg#20). Lọc
     * {@code workspaceId} ngay trong query, cùng lý do mọi câu khác của lane này.
     */
    List<ReviewAsset> findByWorkspaceIdAndDeleteBatchIdInAndDeletedAtIsNotNull(
            String workspaceId, Collection<String> deleteBatchIds);

    /**
     * F1 — hàng trong thùng rác KHÔNG có {@code deleteBatchId}.
     *
     * <p>⚠️ Không phải phòng xa: {@code deleteBatchId} nullable từ baseline, và dữ liệu do hệ Next.js cũ
     * để lại có thể không mang nó. Khôi phục "theo mẻ" với mẻ {@code null} sẽ kéo TOÀN BỘ hàng null của
     * workspace — nên những hàng đó phải đi đường riêng, theo đúng id người dùng chọn.
     */
    List<ReviewAsset> findByWorkspaceIdAndIdInAndDeletedAtIsNotNull(
            String workspaceId, Collection<String> ids);

    /**
     * F1 — gỡ dấu thùng rác cho một mẻ asset. Đối xứng {@link #softDeleteBatch}.
     *
     * <p>Xoá sạch cả ba cột chứ không chỉ {@code deletedAt}: giữ lại {@code deleteBatchId} của một hàng
     * đã sống lại nghĩa là lượt xoá SAU nó (mẻ khác) sẽ không phân biệt được, và lượt khôi phục kế tiếp
     * kéo nhầm. {@code deletedById} cũng vậy — nó trả lời "ai bỏ vào thùng rác", câu hỏi không còn nghĩa
     * khi hàng đã ra khỏi đó.
     *
     * <p>⚠️ {@code orphanedFromPurge} <b>KHÔNG</b> bị xoá ở đây: nó ghi lại rằng mục này đã từng mất chỗ
     * cũ, và đó là sự thật vẫn đúng sau khi khôi phục — F16 D9.1 đặt cột này ra chính vì "ai đó phải biết
     * ở đâu". Đường ghi nó là {@link #reHomeToRoot}.
     *
     * <p>{@code deletedAt IS NOT NULL} trong WHERE: cùng khuôn phòng-đua của {@link #softDeleteBatch},
     * lần này theo chiều ngược. Hai request khôi phục chồng nhau thì chỉ một cái đếm được.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.deletedAt = null, a.deletedById = null, a.deleteBatchId = null,
                   a.rowVersion = a.rowVersion + 1
             WHERE a.id IN :ids AND a.deletedAt IS NOT NULL
               AND a.workspaceId = :workspaceId
            """)
    int restoreBatch(@Param("workspaceId") String workspaceId, @Param("ids") Collection<String> ids);

    /**
     * F2 — đưa một asset về thư mục gốc vì folder cũ của nó vẫn còn trong thùng rác.
     *
     * <p>Asset không có {@code path} riêng (nó đọc theo folder), nên ở đây chỉ hai cột — khác
     * {@code ReviewFolder.reHomeToRoot} bốn cột. {@code ReviewVersion} thì <b>không có đường này chút
     * nào</b>: nó không mang {@code orphanedFromPurge} ({@code P6-8}) và luôn đi theo asset của nó.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.folderId = :folderId, a.orphanedFromPurge = true, a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id AND a.workspaceId = :workspaceId
            """)
    int reHomeToRoot(@Param("workspaceId") String workspaceId,
                     @Param("id") String id,
                     @Param("folderId") String folderId);

    // ── RV Giai đoạn G · File Explorer I ─────────────────────────────────────────────────────────

    long countByWorkspaceIdAndFolderIdAndDeletedAtIsNull(String workspaceId, String folderId);

    /** G7 ungroup — asset sống của thư mục sắp gỡ (kiểm tên ở cha, trả {@code movedAssetIds}). */
    List<ReviewAsset> findByWorkspaceIdAndFolderIdAndDeletedAtIsNull(String workspaceId, String folderId);

    /** G4 — số asset SỐNG trực tiếp theo thư mục: {@code [folderId, count]}. */
    @Query("""
            SELECT a.folderId, count(a) FROM ReviewAsset a
             WHERE a.workspaceId = :workspaceId AND a.folderId IN :folderIds AND a.deletedAt IS NULL
             GROUP BY a.folderId
            """)
    List<Object[]> countLiveByFolder(@Param("workspaceId") String workspaceId,
                                     @Param("folderIds") Collection<String> folderIds);

    /**
     * G7/G8 — tên asset sống ở một thư mục, đã hạ chữ thường bằng {@code lower()} của Postgres — đúng hàm mà
     * {@code review_asset_name_per_folder} dùng, nên so ở Java không lệch với index vì locale.
     */
    @Query("""
            SELECT lower(a.name) FROM ReviewAsset a
             WHERE a.workspaceId = :workspaceId AND a.folderId = :folderId AND a.deletedAt IS NULL
            """)
    List<String> findLiveLowerNamesInFolder(@Param("workspaceId") String workspaceId, @Param("folderId") String folderId);

    /** G8 — dời một asset, CAS {@code rowVersion} (cùng cột C3 ghi — status đổi giữa chừng cũng là 1317). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.folderId = :folderId, a.updatedAt = :now, a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id AND a.workspaceId = :workspaceId AND a.deletedAt IS NULL
               AND a.rowVersion = :expectedRowVersion
            """)
    int casMove(@Param("workspaceId") String workspaceId,
                @Param("id") String id,
                @Param("expectedRowVersion") int expectedRowVersion,
                @Param("folderId") String folderId,
                @Param("now") LocalDateTime now);

    // ── RV Giai đoạn H4/H5 · luật head ──────────────────────────────────────────────────────────────

    /** H quy ước 2 — con trỏ head đọc scalar (không entity): caller vừa chạy {@code @Modifying}, entity trong tay có thể cũ. */
    @Query("SELECT a.currentVersionId FROM ReviewAsset a WHERE a.id = :id")
    String findCurrentVersionId(@Param("id") String id);

    /** H5 gộp — asset có nằm trong board của link chia sẻ nào không (xoá cứng nguồn ⇒ {@code ShareLinkItem} CASCADE). */
    @Query("SELECT CASE WHEN count(i) > 0 THEN true ELSE false END FROM ShareLinkItem i WHERE i.assetId = :assetId")
    boolean isInAnyShareLink(@Param("assetId") String assetId);

    /**
     * H5 gộp — dời đăng ký nhận tin của khách từ nguồn sang đích, trừ email đã đăng ký ở đích (một email một đăng ký mỗi asset).
     * Phần còn lại đi theo {@code GuestSubscription_assetId_fkey} CASCADE khi nguồn bị xoá cứng.
     */
    @CrossWorkspaceQuery("H5 gộp — GuestSubscription không có cột workspaceId; hai assetId đã kiểm cùng workspace dưới khoá cây")
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE GuestSubscription g SET g.assetId = :targetAssetId
             WHERE g.assetId = :sourceAssetId
               AND NOT EXISTS (SELECT 1 FROM GuestSubscription t WHERE t.assetId = :targetAssetId AND t.email = g.email)
            """)
    int moveGuestSubscriptions(@Param("sourceAssetId") String sourceAssetId, @Param("targetAssetId") String targetAssetId);

    /** H5 gộp — CAS {@code rowVersion} của đích trước khi dời gì (client gửi bản đang xem ⇒ {@code 1317}). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.updatedAt = :now, a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id AND a.workspaceId = :workspaceId AND a.deletedAt IS NULL
               AND a.rowVersion = :expectedRowVersion
            """)
    int casTouch(@Param("workspaceId") String workspaceId,
                 @Param("id") String id,
                 @Param("expectedRowVersion") int expectedRowVersion,
                 @Param("now") LocalDateTime now);

    /**
     * H5 gộp — xoá cứng asset nguồn SAU khi mọi version đã dời đi ({@code ReviewVersion_assetId_fkey} là CASCADE: sót một hàng
     * là xoá nó theo). Hệ cũ xoá mềm ⇒ khôi phục ra một asset không có version nào.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM ReviewAsset a WHERE a.id = :id AND a.workspaceId = :workspaceId")
    int hardDelete(@Param("workspaceId") String workspaceId, @Param("id") String id);

    // ── RV Giai đoạn H3 · đổi tên asset ────────────────────────────────────────────────────────────

    /** H3 — có asset SỐNG khác (trừ {@code excludeId}) mang {@code lower(name)} này trong thư mục không. {@code lower()} của Postgres, như index. */
    @Query("""
            SELECT CASE WHEN count(a) > 0 THEN true ELSE false END FROM ReviewAsset a
             WHERE a.workspaceId = :workspaceId AND a.folderId = :folderId AND a.deletedAt IS NULL
               AND lower(a.name) = :lowerName AND a.id <> :excludeId
            """)
    boolean existsLiveNameInFolder(@Param("workspaceId") String workspaceId,
                                   @Param("folderId") String folderId,
                                   @Param("lowerName") String lowerName,
                                   @Param("excludeId") String excludeId);

    /** H3 — đổi tên, CAS {@code rowVersion} trong WHERE (khuôn {@link #casMove}): bị di chuyển / đổi status giữa chừng cũng là 1317. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.name = :name, a.updatedAt = :now, a.rowVersion = a.rowVersion + 1
             WHERE a.id = :id AND a.workspaceId = :workspaceId AND a.deletedAt IS NULL
               AND a.rowVersion = :expectedRowVersion
            """)
    int casRename(@Param("workspaceId") String workspaceId,
                  @Param("id") String id,
                  @Param("expectedRowVersion") int expectedRowVersion,
                  @Param("name") String name,
                  @Param("now") LocalDateTime now);

    /** G7 group — dời một mẻ asset sống sang thư mục vừa tạo, trong cùng transaction với việc tạo nó (§6: không nguyên tử). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.folderId = :folderId, a.updatedAt = :now, a.rowVersion = a.rowVersion + 1
             WHERE a.workspaceId = :workspaceId AND a.id IN :ids AND a.deletedAt IS NULL
            """)
    int moveLiveToFolder(@Param("workspaceId") String workspaceId,
                         @Param("ids") Collection<String> ids,
                         @Param("folderId") String folderId,
                         @Param("now") LocalDateTime now);

    /**
     * G7 ungroup — dời MỌI asset của thư mục về cha, <b>kể cả asset trong thùng rác</b>: {@code ReviewAsset_folderId_fkey}
     * là RESTRICT, bỏ sót chúng thì lệnh xoá cứng thư mục ngay sau nổ FK. Khôi phục sau này đưa chúng về cha — đúng chỗ.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewAsset a
               SET a.folderId = :toFolderId, a.updatedAt = :now, a.rowVersion = a.rowVersion + 1
             WHERE a.workspaceId = :workspaceId AND a.folderId = :fromFolderId
            """)
    int moveAllOutOfFolder(@Param("workspaceId") String workspaceId,
                           @Param("fromFolderId") String fromFolderId,
                           @Param("toFolderId") String toFolderId,
                           @Param("now") LocalDateTime now);

    /**
     * G4 preview — tối đa 2 asset sống có head cho mỗi thư mục (cũ nhất trước), một câu {@code ROW_NUMBER()} thay vì một câu
     * mỗi thư mục: {@code [assetId, folderId, mediaKind, pipelineStatus, muxPlaybackId]}. Enum ép {@code text} để không phải
     * ánh xạ kiểu native của Postgres ở tầng native query.
     */
    @Query(value = """
            SELECT t.id, t."folderId", t."mediaKind", t."pipelineStatus", t."muxPlaybackId" FROM (
                SELECT a.id, a."folderId",
                       CAST(a."mediaKind" AS text) AS "mediaKind",
                       CAST(v."pipelineStatus" AS text) AS "pipelineStatus",
                       v."muxPlaybackId",
                       ROW_NUMBER() OVER (PARTITION BY a."folderId" ORDER BY a."createdAt", a.id) AS rn
                  FROM "ReviewAsset" a
                  JOIN "ReviewVersion" v ON v.id = a."currentVersionId"
                 WHERE a."workspaceId" = :workspaceId AND a."folderId" IN (:folderIds) AND a."deletedAt" IS NULL
            ) t
             WHERE t.rn <= 2
             ORDER BY t."folderId", t.rn
            """, nativeQuery = true)
    List<Object[]> findPreviewTiles(@Param("workspaceId") String workspaceId,
                                    @Param("folderIds") Collection<String> folderIds);
}
