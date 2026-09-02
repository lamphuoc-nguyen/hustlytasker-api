package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewFolder;

import java.time.LocalDateTime;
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
}
