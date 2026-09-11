package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.CommentAttachment;

import java.util.Collection;
import java.util.List;

/**
 * RV D1/D3/D6. Bảng không có {@code workspaceId} — quyền kiểm qua comment → version → workspace ở service (javadoc
 * {@link CommentAttachment}).
 */
@Repository
public interface CommentAttachmentRepository extends JpaRepository<CommentAttachment, String> {

    /** D2 — nạp ảnh đính kèm cho cả trang comment bằng một query. */
    List<CommentAttachment> findByCommentIdIn(Collection<String> commentIds);

    /**
     * D3 — "gắn đúng một lần" ({@code Q-RV-8}) thi hành ở DB: {@code id} là {@code attachmentId} client nhận từ
     * {@code initiate}, và {@code ON CONFLICT (id) DO NOTHING} ⇒ 0 dòng khi object đó đã thuộc một comment khác — kể cả
     * khi hai request tạo comment chạy song song với cùng {@code attachmentId}.
     *
     * <p>Native INSERT thay cho {@code save()}: với id gán tay, {@code save()} đi đường {@code merge} — gặp dòng đã có nó
     * sẽ UPDATE {@code commentId} sang comment mới thay vì báo trùng, tức lặng lẽ "cướp" ảnh của comment kia.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO "CommentAttachment" (id, "commentId", "r2Key", "fileName", "mimeType", "sizeBytes", width, height, "createdAt")
            VALUES (:id, :commentId, :r2Key, :fileName, :mimeType, :sizeBytes, :width, :height, now())
            ON CONFLICT (id) DO NOTHING
            """, nativeQuery = true)
    int insertIfUnclaimed(@Param("id") String id,
                          @Param("commentId") String commentId,
                          @Param("r2Key") String r2Key,
                          @Param("fileName") String fileName,
                          @Param("mimeType") String mimeType,
                          @Param("sizeBytes") long sizeBytes,
                          @Param("width") Integer width,
                          @Param("height") Integer height);
}
