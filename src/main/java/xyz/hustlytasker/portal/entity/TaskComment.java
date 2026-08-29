package xyz.hustlytasker.portal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/**
 * F09 · bình luận ở cấp TASK, hiển thị trên portal của khách. Đối chiếu {@code V1__baseline.sql:1566}.
 *
 * <p><b>KHÔNG phải {@code ReviewComment} của F07/F08.</b> {@code ReviewComment} gắn với một
 * {@code ReviewVersion} và một mốc thời gian trong video; bảng này gắn với một {@code Task}. Hai khái niệm
 * khác nhau, hai bảng khác nhau, và <b>mặc định visibility trái chiều nhau</b> — {@code ReviewComment}
 * mặc định nội bộ, bảng này mặc định {@code CLIENT}. Vì thế F09 KHÔNG mở rộng {@code ReviewCommentService}
 * mà cần service riêng.
 *
 * <p>{@code authorType} là {@code text} tự do (class diagram ghi giá trị {@code CLIENT}), không phải enum —
 * cùng họ nợ "string-as-business-logic" với {@code Task.status} và {@code Task.clientReview}. Giao điểm giữa
 * "ai viết" ({@code authorType}) và "ai thấy được" ({@code visibility}) không được đặc tả ở bất kỳ đâu; đó
 * là câu hỏi mở A-open-6 và §2 query 4 sinh ra để đọc nó từ dữ liệu thật thay vì đoán.
 *
 * <p>⚠️ {@code viaShareLinkId} là {@code text} <b>không có FK</b> — Postgres không bắt được tham chiếu treo.
 *
 * <p><b>F11 (2026-08-28) mapped the action-item group</b> ({@code actionAssignedAt/ById/ToId},
 * {@code actionResolvedAt/ById}) below — the "giao việc" half of the NHÂN VIÊN flow F09 explicitly left open.
 *
 * <p><b>Vẫn CỐ Ý KHÔNG map, và lý do:</b> {@code mentions} ({@code text[]} — dự án chưa có tiền lệ map mảng
 * Postgres; F11 resolves mentions transiently for notify-targeting instead of persisting them, since no
 * diagram method ever reads the column back), {@code pinnedAt}, {@code pinnedById}, {@code spawnedTaskId} —
 * neither the F09 nor the F11 class/state diagrams draw a single method that writes any of these three
 * ("pin comment", "spawn task from comment" don't exist anywhere in either diagram). Bỏ trống là an toàn:
 * Hibernate {@code validate} chỉ đòi cột đã map phải tồn tại, không đòi ngược lại, và cả nhóm đều nullable.
 * Ghi ra đây để lần sau không ai tưởng là sót.
 */
@Entity
@Table(name = "\"TaskComment\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskComment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"taskId\"", nullable = false, columnDefinition = "text")
    private String taskId;

    /** Text tự do; class diagram F09 ghi {@code CLIENT} cho bình luận của khách. */
    @Column(name = "\"authorType\"", nullable = false, columnDefinition = "text")
    private String authorType;

    /** Null khi tác giả là khách qua link (không có tài khoản). */
    @Column(name = "\"authorUserId\"", columnDefinition = "text")
    private String authorUserId;

    /** Không FK — xem javadoc class. */
    @Column(name = "\"viaShareLinkId\"", columnDefinition = "text")
    private String viaShareLinkId;

    @Column(name = "\"clientId\"")
    private Integer clientId;

    /** ⚠️ Mặc định DB là {@code CLIENT} — ngược với {@code ReviewComment.isInternal} của F07. */
    @Builder.Default
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "visibility", nullable = false, columnDefinition = "\"CommentVisibility\"")
    private CommentVisibility visibility = CommentVisibility.CLIENT;

    @Column(name = "body", nullable = false, columnDefinition = "text")
    private String body;

    @Column(name = "\"editedAt\"")
    private LocalDateTime editedAt;

    @Builder.Default
    @Column(name = "\"isDeleted\"", nullable = false)
    private boolean deleted = false;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /** Trả lời một bình luận khác. FK tự trỏ, {@code ON DELETE CASCADE}. */
    @Column(name = "\"parentId\"", columnDefinition = "text")
    private String parentId;

    /** F11 — action item: {@code assignTaskComment(assigneeUserId)} set cả 3 cột assign cùng lúc. */
    @Column(name = "\"actionAssignedAt\"")
    private LocalDateTime actionAssignedAt;

    /** Ai giao (không phải "ai được giao" — xem {@code actionAssignedToId}). */
    @Column(name = "\"actionAssignedById\"", columnDefinition = "text")
    private String actionAssignedById;

    /** Người được giao action item này. Null nghĩa là chưa/không còn giao việc. */
    @Column(name = "\"actionAssignedToId\"", columnDefinition = "text")
    private String actionAssignedToId;

    /** F11 — {@code resolveTaskComment} set; {@code reopenTaskComment} xoá lại thành null. */
    @Column(name = "\"actionResolvedAt\"")
    private LocalDateTime actionResolvedAt;

    /** Ai bấm resolve. */
    @Column(name = "\"actionResolvedById\"", columnDefinition = "text")
    private String actionResolvedById;
}
