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
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * Cây thư mục review, đối chiếu trực tiếp V1__baseline.sql:1301-1322 (nguồn Flyway, không phải checklist).
 *
 * <p><b>Bẫy schema đã kiểm 2026-08-24:</b> {@code ReviewFolder_systemKey_key} là UNIQUE
 * <b>TOÀN CỤC</b> trên đúng cột {@code systemKey} (V1:3154), KHÔNG phải unique theo workspace. Nghĩa là
 * mọi giá trị systemKey bắt buộc phải nhúng workspaceId — xem
 * {@code ReviewFolderPathResolver.rootSystemKey}. Đặt {@code systemKey='root'} sẽ chạy tốt cho workspace
 * đầu tiên rồi vỡ ở workspace thứ hai.
 *
 * <p>Còn một unique index nữa: {@code review_folder_name_per_parent} trên
 * {@code (parentId, lower(name)) WHERE deletedAt IS NULL AND parentId IS NOT NULL} (V1:3630) — nên
 * mọi đường tạo folder con phải chịu được {@code DataIntegrityViolationException} rồi re-select.
 *
 * <p>{@code rowVersion} cùng vai trò {@code Task.version} của F04: optimistic lock cho CAS
 * {@code @Modifying}. KHÔNG đánh {@code @Version} của JPA lên nó — codebase này quản CAS bằng JPQL
 * tường minh để đếm số dòng update được (0 dòng ⇒ CONFLICT), không dựa vào exception của Hibernate.
 */
@Entity
@Table(name = "\"ReviewFolder\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewFolder extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"parentId\"", columnDefinition = "text")
    private String parentId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    // Đường dẫn hiển thị dạng "/" (root) hoặc "/Tasks/{taskId}" — quyết định A13. Có index
    // varchar_pattern_ops (V1:3147) nên prefix-search LIKE 'x%' dùng được index.
    @Column(name = "path", nullable = false, columnDefinition = "text")
    private String path;

    @Column(name = "depth", nullable = false)
    private Integer depth;

    // UNIQUE TOÀN CỤC — xem javadoc class.
    @Column(name = "\"systemKey\"", columnDefinition = "text")
    private String systemKey;

    @Column(name = "\"clientId\"", columnDefinition = "text")
    private String clientId;

    @Column(name = "\"taskId\"", columnDefinition = "text")
    private String taskId;

    /** Stable boundary of a project subfolder's independent raw files; never inferred from its name. */
    @Column(name = "\"projectFolderId\"", columnDefinition = "text")
    private String projectFolderId;

    // Counter phi chuẩn hoá (R5). F06 cập nhật 2 cột này trong CÙNG transaction với việc tạo asset,
    // qua CAS trên rowVersion — xem ReviewFolderRepository.casAddItem.
    @Builder.Default
    @Column(name = "\"itemCount\"", nullable = false)
    private Integer itemCount = 0;

    @Builder.Default
    @Column(name = "\"totalSizeBytes\"", nullable = false)
    private Long totalSizeBytes = 0L;

    @Column(name = "\"createdById\"", columnDefinition = "text")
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

    @Builder.Default
    @Column(name = "\"rowVersion\"", nullable = false)
    private Integer rowVersion = 0;
}
