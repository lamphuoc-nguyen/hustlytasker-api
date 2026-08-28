package xyz.hustlytasker.portal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * F09 · thả cảm xúc lên một {@link TaskComment}. Đối chiếu {@code V1__baseline.sql:1595}.
 *
 * <p>Đúng một trong hai cột tác giả được điền: {@code userId} (nhân viên) hoặc {@code viaShareLinkId}
 * (khách qua portal) — nhưng <b>không có CHECK constraint nào ép điều đó</b>, khác với
 * {@code comment_author_xor} mà {@code ReviewComment} của F07 có. Ràng buộc này phải do tầng service giữ,
 * và không có lưới an toàn ở DB nếu quên.
 *
 * <p>⚠️ {@code viaShareLinkId} là {@code text} không FK. {@code commentId} thì CÓ FK
 * ({@code ON DELETE CASCADE}) — xoá một bình luận sẽ cuốn theo mọi reaction của nó.
 */
@Entity
@Table(name = "\"TaskCommentReaction\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskCommentReaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"commentId\"", nullable = false, columnDefinition = "text")
    private String commentId;

    @Column(name = "emoji", nullable = false, columnDefinition = "text")
    private String emoji;

    /** Null khi người thả là khách qua link. */
    @Column(name = "\"userId\"", columnDefinition = "text")
    private String userId;

    /** Không FK — xem javadoc class. */
    @Column(name = "\"viaShareLinkId\"", columnDefinition = "text")
    private String viaShareLinkId;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
