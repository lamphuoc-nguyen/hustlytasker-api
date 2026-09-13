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
 * Một lần upload cụ thể của {@link ReviewAsset}. Đối chiếu V1__baseline.sql:1327-1364.
 *
 * <p><b>Hai UNIQUE index quyết định thiết kế</b> (kiểm 2026-08-24):
 * <ul>
 *   <li>{@code ReviewVersion_assetId_versionNumber_key} trên {@code (assetId, versionNumber)}
 *       (V1:3175) — DB tự chặn 2 upload song song cấp trùng số. Đây là câu trả lời cho R6 của
 *       checklist: không cần sequence, chỉ cần {@code MAX+1} rồi retry khi va constraint.</li>
 *   <li>{@code ReviewVersion_muxAssetId_key} trên {@code muxAssetId} (V1:3189) — 1 asset Mux không
 *       thể bị gắn vào 2 version, nên webhook không thể "chữa nhầm" version khác.</li>
 * </ul>
 *
 * <p><b>Giữ CẢ {@code r2Key} lẫn {@code muxAssetId}</b> là chủ ý của schema (A9): R2 là kho bản gốc
 * (mất Mux vẫn xử lý lại được), Mux là nhà máy nén + rạp chiếu (mất R2 thì Mux không có gì để kéo).
 * Đừng "dọn" một trong hai.
 *
 * <p>Entity này KHÔNG có {@code rowVersion} — khác {@link ReviewAsset}/{@link ReviewFolder}. Mọi
 * chuyển state của nó đi qua CAS theo {@code pipelineStatus} hiện tại (WHERE pipelineStatus = :expected),
 * đúng khuôn {@code TaskRepository.casClaim} của F05, chứ không theo số version.
 */
@Entity
@Table(name = "\"ReviewVersion\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewVersion extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"assetId\"", nullable = false, columnDefinition = "text")
    private String assetId;

    // 1,2,3... trong phạm vi 1 asset. UNIQUE(assetId, versionNumber) — xem javadoc class.
    @Column(name = "\"versionNumber\"", nullable = false)
    private Integer versionNumber;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"fileName\"", nullable = false, columnDefinition = "text")
    private String fileName;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "\"mediaKind\"", nullable = false)
    private ReviewMediaKind mediaKind;

    @Column(name = "\"mimeType\"", nullable = false, columnDefinition = "text")
    private String mimeType;

    @Column(name = "\"sizeBytes\"", nullable = false)
    private Long sizeBytes;

    // KHÔNG set default ở đây dù DB có DEFAULT 'UPLOADING' — service set tường minh, đúng khuôn
    // Task.status của F04 (Phát hiện #3): giá trị khởi tạo là quyết định nghiệp vụ, không phải mặc định kỹ thuật.
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "\"pipelineStatus\"", nullable = false)
    private ReviewPipelineStatus pipelineStatus;

    @Column(name = "\"errorMessage\"", columnDefinition = "text")
    private String errorMessage;

    @Column(name = "\"uploadedAt\"")
    private LocalDateTime uploadedAt;

    @Column(name = "\"readyAt\"")
    private LocalDateTime readyAt;

    // 7 cột metadata dưới đây do Mux trả về trong webhook video.asset.ready (extractReadyMeta, #37-38).
    // IMAGE không đi qua Mux nên chúng để null — lỗ hổng có ý thức, xem A7.
    @Column(name = "\"durationMs\"")
    private Integer durationMs;

    @Column(name = "\"fpsNumerator\"")
    private Integer fpsNumerator;

    @Column(name = "\"fpsDenominator\"")
    private Integer fpsDenominator;

    @Column(name = "width")
    private Integer width;

    @Column(name = "height")
    private Integer height;

    @Column(name = "\"videoCodec\"", columnDefinition = "text")
    private String videoCodec;

    @Column(name = "\"audioCodec\"", columnDefinition = "text")
    private String audioCodec;

    @Column(name = "\"r2Key\"", columnDefinition = "text")
    private String r2Key;

    @Column(name = "\"muxAssetId\"", columnDefinition = "text")
    private String muxAssetId;

    // Playback policy của asset là "signed" ⇒ id này KHÔNG đủ để xem. Mỗi lượt xem phải kèm một
    // "vé" JWT ngắn hạn do MuxPlaybackTokenIssuer ký — xem ReviewPlaybackService.
    @Column(name = "\"muxPlaybackId\"", columnDefinition = "text")
    private String muxPlaybackId;

    @Column(name = "\"thumbTime\"")
    private Double thumbTime;

    @Column(name = "\"thumbnailKey\"", columnDefinition = "text")
    private String thumbnailKey;

    /** AF C2 (N45 (2), V25) — preview ~1600px (webp) cho link khách tắt tải. Chỉ ảnh; bản copy H6 dùng chung. */
    @Column(name = "\"previewKey\"", columnDefinition = "text")
    private String previewKey;

    /** AF C2 (V25) — server đã kết luận VĨNH VIỄN không sinh được preview (quá trần / không đọc được). Loại trừ {@code previewKey}. */
    @Column(name = "\"previewFailedAt\"")
    private LocalDateTime previewFailedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "\"reviewState\"", nullable = false)
    private ReviewState reviewState;

    @Builder.Default
    @Column(name = "\"commentCount\"", nullable = false)
    private Integer commentCount = 0;

    @Column(name = "\"uploaderId\"", nullable = false, columnDefinition = "text")
    private String uploaderId;

    @Column(name = "\"deletedAt\"")
    private LocalDateTime deletedAt;

    @Column(name = "\"deletedById\"", columnDefinition = "text")
    private String deletedById;

    @Column(name = "\"deleteBatchId\"", columnDefinition = "text")
    private String deleteBatchId;
}
