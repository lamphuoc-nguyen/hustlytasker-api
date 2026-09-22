package xyz.hustlytasker.portal.entity;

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
 * F09 · token cổng của client portal {@code /share/{token}}. Đối chiếu từng cột với
 * {@code V1__baseline.sql:545}.
 *
 * <p><b>KHÔNG phải {@code ShareLink} của F07/F08.</b> Đây là hai bảng khác nhau, hai không gian token
 * khác nhau: {@code ShareLink} trỏ tới một review asset và phục vụ khách vãng lai ẩn danh
 * ({@code /r/{slug}}); {@code ClientShareLink} trỏ tới đúng một {@code Client} và mở ra toàn bộ Task,
 * Invoice, review asset của khách đó. Một token của bảng này KHÔNG được thoả bất kỳ guard nào của F08.
 *
 * <p><b>Không kế thừa {@code BaseEntity}</b>: bảng có {@code createdAt} nhưng KHÔNG có {@code updatedAt}
 * (cùng hình dạng {@code GuestSession} của F08). {@code ddl-auto: validate} sẽ chết ngay lúc boot nếu
 * thêm — đó là cách kiểm chứng, không phải suy đoán.
 *
 * <p><b>Không implement {@code WorkspaceScopedEntity}</b>: bảng không có cột {@code workspaceId}. Phạm vi
 * của một link là ({@code profileId}, {@code clientId}) và các Workspace suy ra từ đó lúc chạy — chính là
 * {@code ShareLinkScope} ở msg#6-7.
 *
 * <p><b>{@code tokenHash} UNIQUE toàn cục</b> ({@code ClientShareLink_tokenHash_key}), không namespace theo
 * client. Ở đây điều đó ĐÚNG chứ không phải thiếu sót như {@code UploadSession.idempotencyKey} của F06 hay
 * {@code GuestSession.tokenHash} của F08: token này chính là danh tính duy nhất của người gọi, không có
 * khoá thứ hai nào để namespace theo — khách không nhập client id, họ chỉ mở một URL.
 *
 * <p><b>Hai credential riêng biệt, đừng gộp:</b> {@code passphraseHash} là mật khẩu của LINK (cùng vai trò
 * {@code ShareLink.passwordHash} bên F08), còn cụm {@code notifyEmail*} là đăng ký NHẬN THÔNG BÁO qua email
 * kèm OTP. Chúng bảo vệ hai thứ khác nhau và không được dùng thay nhau.
 */
@Entity
@Table(name = "\"ClientShareLink\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
// OC D10 (OPEN_ITEMS N16): phạm vi (profileId, clientId) ⇒ khai ProfileScopedEntity cho trục thứ hai của WorkspaceScopedRepositoryTest.
public class ClientShareLink implements xyz.hustlytasker.common.entity.ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    /** sha256 của token thô. Chỉ hash được lưu — token thật chỉ tồn tại trong URL của khách. */
    @Column(name = "\"tokenHash\"", nullable = false, columnDefinition = "text")
    private String tokenHash;

    /** {@code Client.id} là {@code integer} (serial), KHÔNG phải text/UUID như phần lớn dự án. */
    @Column(name = "\"clientId\"", nullable = false)
    private Integer clientId;

    @Column(name = "\"profileId\"", nullable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"createdById\"", columnDefinition = "text")
    private String createdById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"revokedAt\"")
    private LocalDateTime revokedAt;

    @Column(name = "\"expiresAt\"")
    private LocalDateTime expiresAt;

    @Column(name = "\"lastAccessedAt\"")
    private LocalDateTime lastAccessedAt;

    @Builder.Default
    @Column(name = "\"accessCount\"", nullable = false)
    private Integer accessCount = 0;

    @Builder.Default
    @Column(name = "\"allowDownload\"", nullable = false)
    private boolean allowDownload = false;

    @Builder.Default
    @Column(name = "\"allowVideoComments\"", nullable = false)
    private boolean allowVideoComments = true;

    /** Khách có được bấm Approve / Request changes hay không (cụm 2 và 3 của sequence). */
    @Builder.Default
    @Column(name = "\"canApprove\"", nullable = false)
    private boolean canApprove = true;

    /**
     * VX-D28 (V39) — the invited guest this link was sent to; null = the project's general link. Display and
     * bookkeeping only: the link grants exactly what any holder of it gets, email or not.
     */
    @Column(name = "\"guestEmail\"", columnDefinition = "text")
    private String guestEmail;

    /** Mật khẩu của LINK — xem javadoc class về việc không gộp với {@code notifyEmail*}. */
    @Column(name = "\"passphraseHash\"", columnDefinition = "text")
    private String passphraseHash;

    @Builder.Default
    @Column(name = "\"showAllVersions\"", nullable = false)
    private boolean showAllVersions = true;

    // ---- Đăng ký nhận thông báo qua email (OTP), cùng khuôn PIN của F08 Giai đoạn D ----

    @Column(name = "\"notifyEmail\"", columnDefinition = "text")
    private String notifyEmail;

    @Column(name = "\"notifyEmailPending\"", columnDefinition = "text")
    private String notifyEmailPending;

    @Column(name = "\"notifyEmailCodeHash\"", columnDefinition = "text")
    private String notifyEmailCodeHash;

    @Column(name = "\"notifyEmailCodeExpiresAt\"")
    private LocalDateTime notifyEmailCodeExpiresAt;

    @Column(name = "\"notifyEmailVerifiedAt\"")
    private LocalDateTime notifyEmailVerifiedAt;

    /** UNIQUE ({@code ClientShareLink_notifyEmailUnsubToken_key}). */
    @Column(name = "\"notifyEmailUnsubToken\"", columnDefinition = "text")
    private String notifyEmailUnsubToken;
}
