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

import java.time.LocalDateTime;

/**
 * Đăng ký nhận email khi có cập nhật trên một {@link ReviewAsset} — {@code GuestSubscribeLib}. Đối
 * chiếu V1__baseline.sql:789.
 *
 * <p>Kế thừa {@code BaseEntity} bình thường — bảng này CÓ cả {@code createdAt} lẫn {@code updatedAt},
 * khác với 3 bảng guest còn lại (chỉ có {@code createdAt}, hoặc {@code firstSeenAt}/{@code lastSeenAt}).
 *
 * <p><b>UNIQUE {@code (email, assetId)}</b> — một email chỉ subscribe một asset đúng một lần.
 *
 * <p><b>{@code verifiedAt} là NULLABLE kể từ {@code V10} (F08 A12, quyết định của user 2026-08-26)</b>
 * — trước đó nó {@code NOT NULL}, tức bảng không có chỗ cho một đăng ký đang chờ xác minh. Ba trạng
 * thái của một dòng, và chỉ một trong ba được nhận email:
 * <ul>
 *   <li>{@code verifiedAt == null} — tạo bởi một quyết định của khách (msg#49), <b>đang chờ PIN</b>.
 *       KHÔNG nhận email.</li>
 *   <li>{@code verifiedAt != null}, {@code unsubscribedAt == null} — <b>đây là tập DUY NHẤT mà
 *       {@code subscribersOf} (W5-D: người nhận tin nhắn cho khách) được phép gửi tới</b> (A11: verified subscribers only).</li>
 *   <li>{@code unsubscribedAt != null} — đã huỷ, không nhận nữa dù từng verify.</li>
 * </ul>
 * Đừng "dọn" {@code verifiedAt} về non-null: đó chính là cái mà {@code V10} vừa gỡ ra, và làm vậy sẽ
 * biến một cú bấm duyệt video thành một sự đồng ý nhận email mà khách chưa từng bấm.
 */
@Entity
@Table(name = "\"GuestSubscription\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GuestSubscription extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(nullable = false, columnDefinition = "text")
    private String email;

    @Column(name = "\"assetId\"", nullable = false, columnDefinition = "text")
    private String assetId;

    @Column(name = "\"shareLinkId\"", nullable = false, columnDefinition = "text")
    private String shareLinkId;

    @Column(name = "\"guestSessionId\"", columnDefinition = "text")
    private String guestSessionId;

    /** Null = đang chờ PIN. Xem javadoc class — {@code V10} đã gỡ {@code NOT NULL} một cách có chủ đích. */
    @Column(name = "\"verifiedAt\"")
    private LocalDateTime verifiedAt;

    @Column(name = "\"verifyIp\"", columnDefinition = "text")
    private String verifyIp;

    @Column(name = "\"unsubscribedAt\"")
    private LocalDateTime unsubscribedAt;

    @Column(name = "\"unsubscribeToken\"", nullable = false, columnDefinition = "text")
    private String unsubscribeToken;
}
