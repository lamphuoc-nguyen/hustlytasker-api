package xyz.hustlytasker.review.entity;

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
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * Một "tài sản" review (1 file theo nghĩa người dùng), có nhiều {@link ReviewVersion}.
 * Đối chiếu V1__baseline.sql:1248-1269.
 *
 * <p><b>Quan hệ vòng, phải nhớ thứ tự insert:</b> {@code ReviewAsset.currentVersionId →
 * ReviewVersion.id} (UNIQUE, V1:3077) trong khi {@code ReviewVersion.assetId → ReviewAsset.id}. Luôn
 * tạo asset → tạo version → mới update {@code currentVersionId}, không bao giờ ngược lại.
 *
 * <p><b>{@code statusId} KHÔNG phải khoá ngoại</b> (điều tra A6, F06 checklist): không có bảng
 * {@code *Status*} nào trong 68 bảng baseline và cột này không có FK constraint. Nó chứa <i>chuỗi
 * status của Task</i> (vd {@code "Hoàn tất"}) — cùng loại nợ "string-as-business-logic" mà
 * {@code TaskStatusCatalog} của F04 sinh ra để trị. Tên cột là tên gây hiểu nhầm của legacy.
 * <b>Phạm vi F06 chỉ đúng 1 thao tác trên cột này</b>: khi version flip sang READY thì XOÁ nó nếu nó
 * đang giữ một status approved (version mới làm mất hiệu lực phê duyệt cũ). Toàn bộ phần GHI thuộc F07.
 */
@Entity
@Table(name = "\"ReviewAsset\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewAsset extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"folderId\"", nullable = false, columnDefinition = "text")
    private String folderId;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"taskId\"", columnDefinition = "text")
    private String taskId;

    @Column(name = "\"clientId\"", columnDefinition = "text")
    private String clientId;

    // UNIQUE (folderId, lower(name)) WHERE deletedAt IS NULL — review_asset_name_per_folder (V1:3623).
    // Up lại file trùng tên trong cùng folder ⇒ đó là VERSION MỚI của asset này, không phải asset mới.
    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "\"mediaKind\"", nullable = false)
    private ReviewMediaKind mediaKind;

    // Xem javadoc class — KHÔNG phải FK, chứa chuỗi status của Task.
    @Column(name = "\"statusId\"", columnDefinition = "text")
    private String statusId;

    @Builder.Default
    @Column(name = "\"rowVersion\"", nullable = false)
    private Integer rowVersion = 0;

    @Column(name = "\"currentVersionId\"", columnDefinition = "text")
    private String currentVersionId;

    @Column(name = "\"createdById\"", nullable = false, columnDefinition = "text")
    private String createdById;

    @Column(name = "\"deletedAt\"")
    private LocalDateTime deletedAt;

    @Column(name = "\"deletedById\"", columnDefinition = "text")
    private String deletedById;

    @Column(name = "\"deleteBatchId\"", columnDefinition = "text")
    private String deleteBatchId;

    @Builder.Default
    @Column(name = "\"orphanedFromPurge\"", nullable = false)
    private Boolean orphanedFromPurge = false;
}
