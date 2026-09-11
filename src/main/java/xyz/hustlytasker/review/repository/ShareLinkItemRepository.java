package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ShareLinkItem;

import java.util.List;

@Repository
public interface ShareLinkItemRepository extends JpaRepository<ShareLinkItem, String> {

    /**
     * Thêm một asset vào board của một ShareLink — idempotent bằng UNIQUE({@code shareLinkId},
     * {@code assetId}) đã có sẵn ở DB (khác {@link ShareLinkRepository#acquireAdvisoryLock}, chỗ này
     * KHÔNG cần khoá: constraint tự chặn đua, {@code ON CONFLICT DO NOTHING} là đủ). Task gửi khách
     * nhiều lần (nhiều version, nhiều lần approve-send) chỉ cần asset có mặt trong board đúng 1 lần.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO "ShareLinkItem" (id, "shareLinkId", "assetId", "sortIndex", "createdAt")
            VALUES (:id, :shareLinkId, :assetId, 0, now())
            ON CONFLICT ("shareLinkId", "assetId") DO NOTHING
            """, nativeQuery = true)
    void insertIfAbsentForAsset(@Param("id") String id,
                                 @Param("shareLinkId") String shareLinkId,
                                 @Param("assetId") String assetId);

    /**
     * F08 C2 ({@code assertVersionInShare}, msg#40-41): asset này có nằm trong board của link không.
     *
     * <p>Chỉ xét nhánh {@code assetId}. Nhánh {@code folderId} của {@code share_item_scope_xor} chưa
     * có code path nào TẠO ra (xem javadoc {@code ShareLinkItem}) — nếu sau này F15 tạo, đây là chỗ
     * đầu tiên phải mở rộng, vì lúc đó một asset có thể thuộc share qua thư mục cha mà không có dòng
     * {@code ShareLinkItem} riêng nào.
     */
    boolean existsByShareLinkIdAndAssetId(String shareLinkId, String assetId);

    /**
     * F08 B6 — các asset của một board, theo đúng thứ tự {@code sortIndex} mà người tạo link đã xếp.
     *
     * <p>{@code workspaceId} nằm trong WHERE dù {@code shareLinkId} đã hẹp: cùng lý lẽ với
     * {@code ReviewActivityRepository} — "share link này thuộc workspace nào" là sự thật ở BẢNG
     * KHÁC, nên điều kiện phải đi cùng câu query chứ không nằm ở niềm tin của caller.
     * {@code WorkspaceScopedRepositoryTest} canh đúng chỗ này.
     *
     * <p>Chỉ nhánh {@code assetId} — nhánh {@code folderId} chưa có code path nào tạo, xem
     * {@link #existsByShareLinkIdAndAssetId}.
     */
    @Query("""
            SELECT a FROM ReviewAsset a, ShareLinkItem i
             WHERE i.assetId = a.id
               AND i.shareLinkId = :shareLinkId
               AND a.workspaceId = :workspaceId
               AND a.deletedAt IS NULL
             ORDER BY i.sortIndex ASC, a.name ASC
            """)
    List<ReviewAsset> findAssetsForShare(@Param("shareLinkId") String shareLinkId,
                                         @Param("workspaceId") String workspaceId);

    /** RV F1/F3 — các mục của một link theo thứ tự người tạo xếp; caller đã xác minh link thuộc workspace của mình. */
    List<ShareLinkItem> findByShareLinkIdOrderBySortIndexAscAssetIdAsc(String shareLinkId);

    /**
     * RV G7 ungroup — thư mục có đang nằm trong link nào không. {@code ShareLinkItem_folderId_fkey} là {@code ON DELETE
     * CASCADE} (V1:4470): xoá cứng thư mục mà không kiểm ở đây sẽ lặng lẽ rút nó khỏi link của khách.
     */
    long countByFolderId(String folderId);
}
