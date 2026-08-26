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
 * Phiên upload multipart lên R2 của đúng 1 {@link ReviewVersion}. Đối chiếu V1__baseline.sql:1648-1662.
 *
 * <p><b>KHÔNG kế thừa BaseEntity</b>: bảng này chỉ có {@code createdAt}, không có {@code updatedAt}.
 * Kế thừa vào sẽ khiến Hibernate {@code ddl-auto: validate} đỏ ngay lúc boot — đúng loại lỗi
 * "code đúng nhưng chưa từng chạy trong môi trường nó giả định" mà review F01 đã tổng kết.
 *
 * <p><b>KHÔNG implement WorkspaceScopedEntity</b>: bảng không có cột {@code workspaceId}. Quyền truy
 * cập một session luôn phải xác minh gián tiếp qua {@code ReviewVersion.workspaceId} của nó — đừng
 * tin {@code uploadSessionId} người gọi đưa lên.
 *
 * <p><b>{@code idempotencyKey} là UNIQUE TOÀN CỤC</b> ({@code UploadSession_idempotencyKey_key},
 * V1:3476), không phải unique theo user. Cho nên key client gửi lên phải được server hoá thành
 * {@code "{userId}:{clientKey}"} trước khi lưu — nếu lưu thô, 2 user vô tình gửi trùng chuỗi sẽ đá
 * nhau và người thứ hai nhận về session của người thứ nhất.
 */
@Entity
@Table(name = "\"UploadSession\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UploadSession {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"versionId\"", nullable = false, columnDefinition = "text")
    private String versionId;

    // UNIQUE toàn cục — xem javadoc class.
    @Column(name = "\"idempotencyKey\"", columnDefinition = "text")
    private String idempotencyKey;

    @Column(name = "\"r2Key\"", nullable = false, columnDefinition = "text")
    private String r2Key;

    // uploadId của R2 multipart. Với upload single-part (file nhỏ) không có multipart thật, ta lưu
    // hằng SINGLE_PART_UPLOAD_ID vì cột NOT NULL — xem R2Storage.SINGLE_PART_UPLOAD_ID.
    @Column(name = "\"r2UploadId\"", nullable = false, columnDefinition = "text")
    private String r2UploadId;

    @Column(name = "\"partSizeBytes\"", nullable = false)
    private Integer partSizeBytes;

    @Column(name = "\"partsTotal\"", nullable = false)
    private Integer partsTotal;

    @Builder.Default
    @Column(name = "\"partsDone\"", nullable = false)
    private Integer partsDone = 0;

    // Cửa sổ sống của presigned URL. Janitor expireInflightUpload (F1) quét cột này bằng Clock tiêm
    // được (F05 A9) — có index UploadSession_expiresAt_idx (V1:3469).
    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"completedAt\"")
    private LocalDateTime completedAt;

    @Column(name = "\"abortedAt\"")
    private LocalDateTime abortedAt;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
