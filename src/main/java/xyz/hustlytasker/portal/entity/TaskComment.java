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
 * <p><b>Các cột CỐ Ý KHÔNG map, và lý do:</b> {@code mentions} ({@code text[]} — dự án chưa có tiền lệ map
 * mảng Postgres, và F09 không cần nó), cùng nhóm {@code actionAssignedAt/ById/ToId},
 * {@code actionResolvedAt/ById}, {@code pinnedAt}, {@code pinnedById}, {@code spawnedTaskId} — toàn bộ thuộc
 * một luồng giao việc/ghim bình luận phía NHÂN VIÊN chưa được port. Bỏ trống là an toàn: Hibernate
 * {@code validate} chỉ đòi cột đã map phải tồn tại, không đòi ngược lại, và cả nhóm đều nullable. Ghi ra đây
 * để lần sau không ai tưởng là sót.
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
}
