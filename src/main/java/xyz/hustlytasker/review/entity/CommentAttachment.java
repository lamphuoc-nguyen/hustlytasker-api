package xyz.hustlytasker.review.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * RV D1 — ảnh đính kèm một {@link ReviewComment}. Đối chiếu V1__baseline.sql ({@code attachment_image_only}, từ V62 là {@code attachment_image_or_voice} — cho phép cả ghi âm):
 * {@code mimeType LIKE 'image/%'}).
 *
 * <p><b>{@code id} KHÔNG tự sinh</b> — nó là {@code attachmentId} mà {@code POST comment-attachments/initiate} đã phát
 * cho client trước khi client PUT lên R2. Đặt PK bằng đúng id đó là cách "gắn đúng một lần" ({@code Q-RV-8}) được thi
 * hành ở DB: cùng một object R2 không thể thành hai dòng, dù hai request tạo comment chạy song song.
 *
 * <p>Không {@code BaseEntity} (bảng không có {@code updatedAt}), không {@code workspaceId} — cùng ghi chú ở
 * {@link CommentReaction}.
 */
@Entity
@Table(name = "\"CommentAttachment\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CommentAttachment {

    @Id
    private String id;

    @Column(name = "\"commentId\"", nullable = false)
    private String commentId;

    @Column(name = "\"r2Key\"", nullable = false, columnDefinition = "text")
    private String r2Key;

    @Column(name = "\"fileName\"", nullable = false, columnDefinition = "text")
    private String fileName;

    @Column(name = "\"mimeType\"", nullable = false, columnDefinition = "text")
    private String mimeType;

    @Column(name = "\"sizeBytes\"", nullable = false)
    private Long sizeBytes;

    private Integer width;

    private Integer height;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
