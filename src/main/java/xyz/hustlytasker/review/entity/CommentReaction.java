package xyz.hustlytasker.review.entity;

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
 * RV D1 — một emoji của một người trên một {@link ReviewComment}. Đối chiếu V1__baseline.sql.
 *
 * <p><b>KHÔNG extends {@code BaseEntity}</b>: bảng chỉ có {@code createdAt}, không có {@code updatedAt} — kế thừa sẽ
 * insert một cột không tồn tại. {@code createdAt} vì thế set tay lúc ghi.
 *
 * <p><b>KHÔNG có {@code workspaceId}</b> ⇒ {@code WorkspaceScopedRepositoryTest} không soi được bảng này. Quyền luôn kiểm
 * gián tiếp: comment → version → {@code workspaceId}; không repository method nào ở đây được gọi với id lấy thẳng từ
 * client mà chưa qua bước đó.
 *
 * <p><b>{@code reaction_actor_xor}</b>: đúng một trong {@code userId} (nhân viên) / {@code guestSessionId} (khách).
 * <b>{@code reactorKey}</b> là khoá gộp cả hai loại người cho unique index {@code (commentId, reactorKey, emoji)}:
 * {@code u:{userId}} hoặc {@code g:{guestSessionId}} — quy ước của Java, đặt tại {@code ReviewCommentServiceImpl}.
 */
@Entity
@Table(name = "\"CommentReaction\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CommentReaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "\"commentId\"", nullable = false)
    private String commentId;

    @Column(nullable = false, columnDefinition = "text")
    private String emoji;

    @Column(name = "\"userId\"")
    private String userId;

    @Column(name = "\"guestSessionId\"")
    private String guestSessionId;

    @Column(name = "\"reactorKey\"", nullable = false)
    private String reactorKey;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
