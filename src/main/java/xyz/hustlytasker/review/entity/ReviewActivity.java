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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * Nhật ký hoạt động best-effort của module review — KHÔNG phải audit trail nghiệp vụ (đó là
 * {@code TaskStatusHistory}, quyết định A2 của F07). Đối chiếu V1__baseline.sql.
 *
 * <p><b>{@code type} là text tự do</b>, không enum — checklist F07 §0 chốt dùng ngay
 * {@code "TASK_SENT_TO_CLIENT"} (#27) không cần migration thêm giá trị.
 *
 * <p><b>KHÔNG có {@code updatedAt}</b> (bảng chỉ insert) — đứng riêng, không extends
 * {@code BaseEntity}, cùng lý do {@link ShareLinkItem}.
 *
 * <p><b>Ghi best-effort</b>: mọi lời gọi {@code save()} trên entity này nằm trong khối bridge của
 * {@code TaskSyncService} — lỗi ở đây KHÔNG được phép làm rollback flip {@code Task.status} đã commit
 * (#32). Không có repository query nhiều dòng nào trên entity này ở Giai đoạn B — chỉ {@code save()}.
 */
@Entity
@Table(name = "\"ReviewActivity\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewActivity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "type", nullable = false, columnDefinition = "text")
    private String type;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"taskId\"", columnDefinition = "text")
    private String taskId;

    @Column(name = "\"folderId\"", columnDefinition = "text")
    private String folderId;

    @Column(name = "\"assetId\"", columnDefinition = "text")
    private String assetId;

    @Column(name = "\"versionId\"", columnDefinition = "text")
    private String versionId;

    @Column(name = "\"commentId\"", columnDefinition = "text")
    private String commentId;

    @Column(name = "\"shareLinkId\"", columnDefinition = "text")
    private String shareLinkId;

    @Column(name = "\"actorUserId\"", columnDefinition = "text")
    private String actorUserId;

    @Column(name = "\"guestSessionId\"", columnDefinition = "text")
    private String guestSessionId;

    @Column(name = "\"guestName\"", columnDefinition = "text")
    private String guestName;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Object meta;

    @Column(name = "\"createdAt\"", nullable = false)
    private LocalDateTime createdAt;
}
