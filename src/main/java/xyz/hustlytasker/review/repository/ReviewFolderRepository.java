package xyz.hustlytasker.review.repository;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewFolder;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ReviewFolderRepository extends JpaRepository<ReviewFolder, String> {

    /**
     * {@code systemKey} là UNIQUE TOÀN CỤC (V1:3154), nên tra theo nó không cần lọc workspaceId —
     * giá trị đã tự mang workspaceId bên trong (xem {@code ReviewFolderPathResolver.rootSystemKey}).
     */
    Optional<ReviewFolder> findBySystemKey(String systemKey);

    Optional<ReviewFolder> findByWorkspaceIdAndParentIdAndNameAndDeletedAtIsNull(
            String workspaceId, String parentId, String name);

    /**
     * Cập nhật 2 counter phi chuẩn hoá của folder (R5) khi thêm/bớt asset.
     *
     * <p>Cố ý dùng phép cộng NGAY TRONG SQL thay vì đọc-sửa-ghi hay CAS theo {@code rowVersion}:
     * hai upload song song vào cùng một folder là chuyện bình thường, và {@code SET x = x + 1} là
     * atomic ở tầng DB nên không bao giờ mất số đếm. CAS ở đây sẽ chỉ đẻ thêm vòng retry để giải
     * quyết một vấn đề mà DB đã giải quyết sẵn.
     *
     * <p><b>KHÔNG bump {@code rowVersion}</b> (RV G, quy ước 3 — trước G câu này có bump). {@code rowVersion} canh những
     * thứ người dùng sửa (tên, chỗ đứng); counter thì không ai sửa tay. Giữ bump nghĩa là mọi upload vào một thư mục làm
     * lượt đổi tên / di chuyển kế tiếp của client — vốn cầm {@code rowVersion} từ danh sách — nhận 409 oan. Test G9
     * "upload rồi đổi tên bằng rowVersion cũ" canh đúng chỗ này.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewFolder f
               SET f.itemCount = f.itemCount + :itemDelta,
                   f.totalSizeBytes = f.totalSizeBytes + :sizeDelta
             WHERE f.id = :id
            """)
    int addToCounters(@Param("id") String id,
                      @Param("itemDelta") int itemDelta,
                      @Param("sizeDelta") long sizeDelta);

    /**
     * F16 D9.3 / OPEN_ITEMS H18 — đếm folder đã soft-delete quá cửa sổ trash.
     *
     * <p><b>Không có sweep nào xoá chúng, và điều đó là CỐ Ý.</b> Purge của F16 chạy theo VERSION
     * (D9.3), nên {@code ReviewFolder.deletedAt} không ai đọc và folder đã xoá mềm tích luỹ vĩnh viễn.
     * Đó là lỗ hổng của THIẾT KẾ CŨ, kế thừa cùng workflow — hệ Next.js cũ cũng không đọc cột này.
     *
     * <p>F16 <b>đo</b> nó thay vì <b>vá</b> nó: vá là build một sweep cấp folder mà không diagram nào
     * vẽ. Đếm thì miễn phí, và nó biến một ẩn số thành một con số trong log — đúng thứ H18 cần để có
     * ngày được quyết định thật.
     */
    long countByDeletedAtIsNotNullAndDeletedAtBefore(LocalDateTime cutoff);

    /**
     * F16 D9.1 — đánh dấu folder là "có con bị purge mà việc dọn ngoài DB đã hỏng".
     *
     * <p>Cột {@code orphanedFromPurge} có sẵn trong baseline từ hệ cũ và <b>trước F16 chưa dòng code
     * nào ghi vào nó</b> — nó tồn tại để ghi kết quả của một cuộc purge mà không code nào thực hiện.
     * Đường ghi duy nhất là nhánh {@code AFTER_COMMIT} của {@code ReviewTrashPurgeService}: DB đã xoá
     * xong (commit rồi), nhưng lời gọi xoá Mux/R2 sau đó thất bại, nên media mồ côi còn nằm lại và
     * ai đó phải biết ở đâu.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE ReviewFolder f SET f.orphanedFromPurge = true WHERE f.id = :id")
    int markOrphanedFromPurge(@Param("id") String id);

    // ── P6 Giai đoạn E · deleteItems + listTrash ──────────────────────────────────────────────────

    /**
     * E1 — một tầng con CÒN SỐNG của các folder đang duyệt, dùng cho BFS xuống subtree.
     *
     * <p><b>Đi theo {@code parentId} chứ không theo {@code path} prefix</b>, dù cột {@code path} có index
     * {@code varchar_pattern_ops} sẵn (V1:3147) và một câu {@code LIKE '/a/b%'} trông gọn hơn. Lý do:
     * {@code path} là chuỗi HIỂN THỊ ({@code /Tasks/{taskId}}), không phải khoá — hai folder khác nhánh
     * hoàn toàn có thể mang cùng một {@code path}, và không constraint nào cấm. BFS theo khoá ngoại thì
     * đúng bất kể {@code path} có nhất quán hay không; đây cũng là lý do F4 của Giai đoạn F phải VIẾT LẠI
     * {@code path} khi re-home.
     *
     * <p>{@code deletedAt IS NULL}: đã trong thùng rác thì không kéo lại (hợp đồng idempotent của E1).
     */
    List<ReviewFolder> findByWorkspaceIdAndParentIdInAndDeletedAtIsNull(
            String workspaceId, Collection<String> parentIds);

    /** E1 — nạp đúng các folder người dùng chọn, đã lọc theo workspace (chặn IDOR ngay trong query). */
    List<ReviewFolder> findByWorkspaceIdAndIdIn(String workspaceId, Collection<String> ids);

    /**
     * E3 — trang đầu của {@code listTrash}: mọi folder đã xoá mềm trong workspace, mới xoá trước.
     *
     * <p>Sắp theo {@code (deletedAt DESC, id DESC)} — đúng cặp mà {@code ReviewTrashCursor} mã hoá.
     * {@code Limit} của Spring Data chứ không {@code Pageable}: đây là keyset, không offset, nên một
     * {@code Pageable} ở đây sẽ mời người sau truyền {@code page=2} và nhận kết quả sai lặng lẽ.
     */
    @Query("""
            SELECT f FROM ReviewFolder f
            WHERE f.workspaceId = :workspaceId AND f.deletedAt IS NOT NULL
            ORDER BY f.deletedAt DESC, f.id DESC
            """)
    List<ReviewFolder> findTrashFirstPage(@Param("workspaceId") String workspaceId, Limit limit);

    /** E3 — trang sau, keyset theo con trỏ. Cùng thứ tự với {@link #findTrashFirstPage}. */
    @Query("""
            SELECT f FROM ReviewFolder f
            WHERE f.workspaceId = :workspaceId AND f.deletedAt IS NOT NULL
              AND (f.deletedAt < :cursorDeletedAt
                   OR (f.deletedAt = :cursorDeletedAt AND f.id < :cursorId))
            ORDER BY f.deletedAt DESC, f.id DESC
            """)
    List<ReviewFolder> findTrashAfter(@Param("workspaceId") String workspaceId,
                                      @Param("cursorDeletedAt") LocalDateTime cursorDeletedAt,
                                      @Param("cursorId") String cursorId,
                                      Limit limit);

    /**
     * E1 — đóng dấu thùng rác cho một mẻ folder trong MỘT câu UPDATE.
     *
     * <p>{@code updateMany} là nguyên văn thứ diagram vẽ cho lane Client (msg#8); ở đây cùng lý do và
     * thêm một lý do nữa: mẻ có thể lên tới hàng trăm dòng sau BFS, và đọc-sửa-ghi từng entity qua
     * Hibernate sẽ sinh đúng ngần ấy câu UPDATE.
     *
     * <p>{@code deletedAt IS NULL} trong mệnh đề WHERE là <b>lớp thứ hai</b> của hợp đồng idempotent; lớp
     * thứ nhất là bộ lọc trong service (BFS chỉ gom hàng còn sống). ⚠️ <b>Hai lớp này RIÊNG LẺ đều thừa,
     * CÙNG NHAU mới cần</b> — mutation test 2026-09-04 đo được đúng điều đó: gỡ một lớp bất kỳ thì cả 13
     * test vẫn xanh, gỡ cả hai thì {@code reSelectingItemsAlreadyInTheTrashChangesNothing} đỏ. Đừng đọc
     * kết quả đó thành "một trong hai là code chết" rồi dọn đi: lớp WHERE là thứ DUY NHẤT còn tác dụng
     * khi hai request xoá chồng nhau (giữa lần SELECT của service và lần UPDATE này, request kia có thể
     * đã đóng dấu xong), và một test tích hợp không dựng được cuộc đua đó một cách tất định.
     *
     * <p>Điều nó bảo vệ, nói cho rõ: hàng đã bị lượt trước đóng dấu KHÔNG bị lượt này ghi đè
     * {@code deleteBatchId}, nên mẻ của lượt trước vẫn khôi phục lại được đúng phạm vi cũ.
     *
     * <p>⚠️ <b>{@code workspaceId} trong WHERE là lớp bảo vệ THỨ HAI chống rò xuyên tenant, và nó có mặt
     * ở đây vì {@code WorkspaceScopedRepositoryTest} đã ĐỎ khi nó vắng</b> (P6 E4, 2026-09-04). Service
     * gọi câu này đã tự đối chiếu từng id với workspace trước đó, nên về mặt luồng hiện tại nó là thừa —
     * nhưng một {@code UPDATE ... WHERE id IN (...)} không mang trục tenant là đúng hình dạng mà lá chắn
     * đó tồn tại để chặn, và caller thứ hai sẽ không có lời nhắc nào. Đánh
     * {@code @CrossWorkspaceQuery} để làm test xanh lại là câu trả lời SAI ở đây: chú thích đó dành cho
     * query cố ý chạy xuyên workspace, không phải cho query quên lọc.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewFolder f
               SET f.deletedAt = :now, f.deletedById = :userId, f.deleteBatchId = :batchId,
                   f.rowVersion = f.rowVersion + 1
             WHERE f.id IN :ids AND f.deletedAt IS NULL
               AND f.workspaceId = :workspaceId
            """)
    int softDeleteBatch(@Param("workspaceId") String workspaceId,
                        @Param("ids") Collection<String> ids,
                        @Param("now") LocalDateTime now,
                        @Param("userId") String userId,
                        @Param("batchId") String batchId);

    // ── P6 Giai đoạn F · restoreItems ─────────────────────────────────────────────────────────────

    /**
     * F1 — mọi hàng folder đang trong thùng rác thuộc các mẻ đã cho.
     *
     * <p>Đây là câu biến "người dùng chọn vài mục" thành "khôi phục cả mẻ" (msg#20). Lọc
     * {@code workspaceId} ngay trong query, cùng lý do mọi câu khác của lane này.
     */
    List<ReviewFolder> findByWorkspaceIdAndDeleteBatchIdInAndDeletedAtIsNotNull(
            String workspaceId, Collection<String> deleteBatchIds);

    /**
     * F1 — hàng trong thùng rác KHÔNG có {@code deleteBatchId}.
     *
     * <p>⚠️ Không phải phòng xa: {@code deleteBatchId} nullable từ baseline, và dữ liệu do hệ Next.js cũ
     * để lại có thể không mang nó. Khôi phục "theo mẻ" với mẻ {@code null} sẽ kéo TOÀN BỘ hàng null của
     * workspace — nên những hàng đó phải đi đường riêng, theo đúng id người dùng chọn.
     */
    List<ReviewFolder> findByWorkspaceIdAndIdInAndDeletedAtIsNotNull(
            String workspaceId, Collection<String> ids);

    /**
     * F1 — gỡ dấu thùng rác cho một mẻ folder. Đối xứng {@link #softDeleteBatch}.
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
            UPDATE ReviewFolder f
               SET f.deletedAt = null, f.deletedById = null, f.deleteBatchId = null,
                   f.rowVersion = f.rowVersion + 1
             WHERE f.id IN :ids AND f.deletedAt IS NOT NULL
               AND f.workspaceId = :workspaceId
            """)
    int restoreBatch(@Param("workspaceId") String workspaceId, @Param("ids") Collection<String> ids);

    /**
     * F2 + F4 — đưa một folder về thư mục gốc của workspace vì cha cũ của nó không còn dùng được.
     *
     * <p>Bốn cột đổi cùng lúc, và bỏ sót cột nào cũng để lại dữ liệu tự mâu thuẫn: {@code parentId} là
     * chỗ đứng thật, {@code path}/{@code depth} là chỗ đứng mà UI đọc (F4 — không viết lại thì
     * {@code path} chỉ vào một cây không còn tồn tại), {@code orphanedFromPurge} là dấu "mục này đã mất
     * chỗ cũ" mà F16 D9.1 định nghĩa.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewFolder f
               SET f.parentId = :parentId, f.path = :path, f.depth = :depth,
                   f.orphanedFromPurge = true, f.rowVersion = f.rowVersion + 1
             WHERE f.id = :id AND f.workspaceId = :workspaceId
            """)
    int reHomeToRoot(@Param("workspaceId") String workspaceId,
                     @Param("id") String id,
                     @Param("parentId") String parentId,
                     @Param("path") String path,
                     @Param("depth") int depth);

    /**
     * F4 — viết lại {@code path}/{@code depth} cho hậu duệ của một folder vừa bị re-home.
     *
     * <p>Tách khỏi {@link #reHomeToRoot} vì hậu duệ <b>KHÔNG</b> được đánh {@code orphanedFromPurge}:
     * chúng không mất cha, cha chúng chỉ dọn nhà. Gộp hai câu lại sẽ đánh dấu cả cây và biến cột đó
     * thành vô nghĩa.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewFolder f
               SET f.path = :path, f.depth = :depth, f.rowVersion = f.rowVersion + 1
             WHERE f.id = :id AND f.workspaceId = :workspaceId
            """)
    int rewritePath(@Param("workspaceId") String workspaceId,
                    @Param("id") String id,
                    @Param("path") String path,
                    @Param("depth") int depth);

    // ── RV Giai đoạn G · File Explorer I ─────────────────────────────────────────────────────────

    /**
     * G — khoá cây của một workspace ({@code "review:tree:" + workspaceId}), giữ tới hết transaction. Mọi đường ghi cây
     * (tạo, đổi tên, di chuyển, group, ungroup) đọc lại và kiểm tên DƯỚI khoá này; khuôn {@code ShareLinkRepository}.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireAdvisoryLock(@Param("key") String key);

    Optional<ReviewFolder> findByIdAndDeletedAtIsNull(String id);

    /** G1 quy ước 4 — thư mục task tra theo cột {@code taskId}, xem {@code ReviewFolderPathResolver.ensureTaskFolder}. */
    Optional<ReviewFolder> findFirstByWorkspaceIdAndTaskIdAndDeletedAtIsNullOrderByCreatedAtAsc(String workspaceId, String taskId);

    /** Velox project folder — oldest live folder tagged with this client (legacy rows may carry the column too). */
    Optional<ReviewFolder> findFirstByWorkspaceIdAndClientIdAndDeletedAtIsNullOrderByCreatedAtAsc(String workspaceId, String clientId);

    /** G2 — cả cây sống; caller truyền {@code Limit} = trần + 1 để phân biệt "đúng trần" với "vượt trần". */
    List<ReviewFolder> findByWorkspaceIdAndDeletedAtIsNullOrderByNameAsc(String workspaceId, Limit limit);

    /** G3/G4 — thư mục con sống trực tiếp (danh sách con, kiểm tên anh em). */
    List<ReviewFolder> findByWorkspaceIdAndParentIdAndDeletedAtIsNullOrderByNameAsc(String workspaceId, String parentId);

    /**
     * G3/G8 — một tầng con, <b>KỂ CẢ hàng trong thùng rác</b>: khác {@link #findByWorkspaceIdAndParentIdInAndDeletedAtIsNull}
     * của P6. Viết lại {@code path}/{@code depth} và đo chiều cao cây con phải thấy cả hậu duệ đã xoá mềm — khôi phục sau này
     * đọc lại đúng những cột đó.
     */
    List<ReviewFolder> findByWorkspaceIdAndParentIdIn(String workspaceId, Collection<String> parentIds);

    /** G7 ungroup — còn con nào không, KỂ CẢ đã xoá mềm ({@code ReviewFolder_parentId_fkey} là RESTRICT — §6). */
    boolean existsByWorkspaceIdAndParentId(String workspaceId, String parentId);

    /** G4 — số thư mục con SỐNG theo cha: {@code [parentId, count]}. */
    @Query("""
            SELECT f.parentId, count(f) FROM ReviewFolder f
             WHERE f.workspaceId = :workspaceId AND f.parentId IN :parentIds AND f.deletedAt IS NULL
             GROUP BY f.parentId
            """)
    List<Object[]> countLiveChildrenByParent(@Param("workspaceId") String workspaceId,
                                             @Param("parentIds") Collection<String> parentIds);

    /**
     * G4 — tổng byte version sống của CẢ cây con sống, cho từng thư mục đã cho: {@code [folderId, bytes]}. Thư mục không có
     * byte nào không có dòng. Tính sống thay vì đọc {@code totalSizeBytes} vì counter lưu đã trôi được (G quy ước 2 —
     * {@code RV-25}). {@code lvl < 100} là phanh cho dữ liệu hỏng có chu trình {@code parentId}, cùng trần BFS của P6.
     */
    @Query(value = """
            WITH RECURSIVE sub(root_id, id, lvl) AS (
                SELECT f.id, f.id, 0 FROM "ReviewFolder" f
                 WHERE f."workspaceId" = :workspaceId AND f.id IN (:folderIds)
                UNION ALL
                SELECT sub.root_id, c.id, sub.lvl + 1 FROM "ReviewFolder" c
                  JOIN sub ON c."parentId" = sub.id
                 WHERE c."workspaceId" = :workspaceId AND c."deletedAt" IS NULL AND sub.lvl < 100
            )
            SELECT sub.root_id, COALESCE(SUM(v."sizeBytes"), 0)
              FROM sub
              JOIN "ReviewAsset" a ON a."folderId" = sub.id AND a."deletedAt" IS NULL
              JOIN "ReviewVersion" v ON v."assetId" = a.id AND v."deletedAt" IS NULL
             GROUP BY sub.root_id
            """, nativeQuery = true)
    List<Object[]> sumLiveSubtreeBytes(@Param("workspaceId") String workspaceId,
                                       @Param("folderIds") Collection<String> folderIds);

    /** G3 PATCH — đổi tên, CAS {@code rowVersion} TRONG câu UPDATE (một cơ chế cho 1317, khuôn C3/F4). */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewFolder f
               SET f.name = :name, f.path = :path, f.updatedAt = :now, f.rowVersion = f.rowVersion + 1
             WHERE f.id = :id AND f.workspaceId = :workspaceId AND f.deletedAt IS NULL
               AND f.rowVersion = :expectedRowVersion
            """)
    int casRename(@Param("workspaceId") String workspaceId,
                  @Param("id") String id,
                  @Param("expectedRowVersion") int expectedRowVersion,
                  @Param("name") String name,
                  @Param("path") String path,
                  @Param("now") LocalDateTime now);

    /** G8 — đổi cha, CAS {@code rowVersion}. Hậu duệ viết lại bằng {@link #rewritePath}. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewFolder f
               SET f.parentId = :parentId, f.path = :path, f.depth = :depth, f.updatedAt = :now,
                   f.rowVersion = f.rowVersion + 1
             WHERE f.id = :id AND f.workspaceId = :workspaceId AND f.deletedAt IS NULL
               AND f.rowVersion = :expectedRowVersion
            """)
    int casMove(@Param("workspaceId") String workspaceId,
                @Param("id") String id,
                @Param("expectedRowVersion") int expectedRowVersion,
                @Param("parentId") String parentId,
                @Param("path") String path,
                @Param("depth") int depth,
                @Param("now") LocalDateTime now);

    /**
     * G7 ungroup — xoá cứng hàng thư mục ĐÃ RỖNG. Caller bảo đảm trước (dưới khoá cây): không còn con kể cả đã xoá mềm, không
     * còn asset kể cả trong thùng rác, không {@code ShareLinkItem} nào trỏ tới. Đường xoá cứng duy nhất của module ngoài purge.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM ReviewFolder f WHERE f.id = :id AND f.workspaceId = :workspaceId")
    int hardDeleteEmpty(@Param("workspaceId") String workspaceId, @Param("id") String id);
}
