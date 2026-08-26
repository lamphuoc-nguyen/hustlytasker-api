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
 * Một mục (folder HOẶC asset) nằm trong phạm vi hiển thị của một {@link ShareLink}. Đối chiếu
 * V1__baseline.sql — bảng này KHÔNG có {@code updatedAt} (khác mọi entity khác kế thừa
 * {@code BaseEntity}), nên đứng riêng thay vì extends nó.
 *
 * <p>{@code share_item_scope_xor}: đúng một trong hai {@code folderId}/{@code assetId} — F07 chỉ
 * dùng nhánh {@code assetId} (một asset cụ thể được thêm vào board khi duyệt-gửi-khách);
 * {@code folderId} (chia sẻ nguyên thư mục) chưa có code path nào tạo.
 *
 * <p>UNIQUE({@code shareLinkId}, {@code assetId}) đã có sẵn ở DB — thêm cùng một asset vào cùng một
 * share lần thứ hai (vd task gửi khách qua nhiều version) là no-op, xem
 * {@code ShareLinkItemRepository.insertIfAbsentForAsset}.
 */
@Entity
@Table(name = "\"ShareLinkItem\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShareLinkItem {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"shareLinkId\"", nullable = false, columnDefinition = "text")
    private String shareLinkId;

    @Column(name = "\"folderId\"", columnDefinition = "text")
    private String folderId;

    @Column(name = "\"assetId\"", columnDefinition = "text")
    private String assetId;

    @Builder.Default
    @Column(name = "\"sortIndex\"", nullable = false)
    private Integer sortIndex = 0;

    @Column(name = "\"createdAt\"", nullable = false)
    private LocalDateTime createdAt;
}
