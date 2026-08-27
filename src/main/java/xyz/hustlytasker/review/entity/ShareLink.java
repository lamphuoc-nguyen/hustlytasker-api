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
 * Link chia sẻ {@code /r/[slug]} cho khách xem/duyệt task. Đối chiếu V1__baseline.sql.
 *
 * <p><b>{@code taskId} KHÔNG unique</b> — một task có thể có nhiều {@link ShareLink} (vd link tuỳ
 * chỉnh admin tự tạo sau này, thuộc F09/F10, ngoài phạm vi F07). F07 chỉ tạo/dùng đúng MỘT link
 * "chính" cho mỗi task, phân biệt bằng {@code name = "CLIENT_BOARD"} — xem
 * {@code SharesService.getOrCreatePrimaryShareForAsset}. Vì không có UNIQUE constraint nào chặn 2
 * link CLIENT_BOARD cùng tồn tại cho 1 task, việc get-or-create phải nằm sau một
 * {@code pg_advisory_xact_lock}, không cậy được vào DB tự chặn đua (khác khuôn CAS/unique-constraint
 * mọi race khác của dự án).
 */
@Entity
@Table(name = "\"ShareLink\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShareLink extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "slug", nullable = false, columnDefinition = "text")
    private String slug;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"taskId\"", columnDefinition = "text")
    private String taskId;

    /** F07 dùng {@code "CLIENT_BOARD"} cho link chính auto-tạo — xem javadoc class. */
    @Column(name = "name", columnDefinition = "text")
    private String name;

    // CAS thủ công đúng khuôn Task.version/ReviewAsset.rowVersion (A4) — KHÔNG dùng @Version.
    @Builder.Default
    @Column(name = "\"rowVersion\"", nullable = false)
    private Integer rowVersion = 0;

    @Builder.Default
    @Column(name = "\"allowComments\"", nullable = false)
    private boolean allowComments = true;

    @Builder.Default
    @Column(name = "\"allowDownload\"", nullable = false)
    private boolean allowDownload = false;

    @Builder.Default
    @Column(name = "\"downloadOnlyWhenApproved\"", nullable = false)
    private boolean downloadOnlyWhenApproved = true;

    @Builder.Default
    @Column(name = "\"showAllVersions\"", nullable = false)
    private boolean showAllVersions = false;

    @Column(name = "\"passwordHash\"", columnDefinition = "text")
    private String passwordHash;

    @Column(name = "\"expiresAt\"")
    private LocalDateTime expiresAt;

    @Column(name = "\"revokedAt\"")
    private LocalDateTime revokedAt;

    @Builder.Default
    @Column(name = "\"viewCount\"", nullable = false)
    private Integer viewCount = 0;

    @Column(name = "\"lastViewedAt\"")
    private LocalDateTime lastViewedAt;

    @Column(name = "\"createdById\"", nullable = false, columnDefinition = "text")
    private String createdById;

    /**
     * F08 A9 — the client this link belongs to, if known ahead of time. Nullable: F07's own
     * {@code CLIENT_BOARD} links never set this. {@code Client.id} is {@code Integer} (serial), not
     * this project's usual UUID/text — see {@code Client.java}.
     */
    @Column(name = "\"clientId\"")
    private Integer clientId;
}
