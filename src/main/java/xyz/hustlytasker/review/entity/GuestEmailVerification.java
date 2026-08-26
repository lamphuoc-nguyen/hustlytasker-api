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
 * PIN double-opt-in cho {@code GuestSubscribeLib.requestGuestPin/verifyGuestPin} (Giai đoạn D). Đối
 * chiếu V1__baseline.sql:755.
 *
 * <p><b>KHÔNG kế thừa BaseEntity</b>: bảng chỉ có {@code createdAt}, không có {@code updatedAt} — đúng
 * khuôn {@code UploadSession}/{@code GuestSession}.
 *
 * <p><b>{@code attempts} phải sống sót qua exception bị ném</b> — F01-12/F06 D2's lesson:
 * {@code noRollbackFor} trên service method ghi tăng {@code attempts} rồi ném lỗi khi vượt cap. Test
 * bắt buộc qua HTTP thật, không Mockito (gọi thẳng method bỏ qua proxy {@code @Transactional}).
 */
@Entity
@Table(name = "\"GuestEmailVerification\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GuestEmailVerification {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(nullable = false, columnDefinition = "text")
    private String email;

    @Column(name = "\"codeHash\"", nullable = false, columnDefinition = "text")
    private String codeHash;

    @Column(name = "\"shareLinkId\"", nullable = false, columnDefinition = "text")
    private String shareLinkId;

    @Builder.Default
    @Column(nullable = false)
    private Integer attempts = 0;

    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"consumedAt\"")
    private LocalDateTime consumedAt;

    @Column(name = "\"requestIp\"", columnDefinition = "text")
    private String requestIp;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
