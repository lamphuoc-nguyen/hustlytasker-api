package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewFolder;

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
     * <p>{@code rowVersion} vẫn được bump để mọi optimistic-lock khác trên folder này biết là nó đã đổi.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE ReviewFolder f
               SET f.itemCount = f.itemCount + :itemDelta,
                   f.totalSizeBytes = f.totalSizeBytes + :sizeDelta,
                   f.rowVersion = f.rowVersion + 1
             WHERE f.id = :id
            """)
    int addToCounters(@Param("id") String id,
                      @Param("itemDelta") int itemDelta,
                      @Param("sizeDelta") long sizeDelta);
}
