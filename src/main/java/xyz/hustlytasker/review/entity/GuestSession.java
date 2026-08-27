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
 * A guest's identity on one {@link ShareLink} — created at {@code POST .../identity}, or inline from a
 * guest comment/decision body. Đối chiếu V1__baseline.sql:772.
 *
 * <p><b>KHÔNG kế thừa BaseEntity</b>: bảng không có {@code updatedAt}, có {@code firstSeenAt}/
 * {@code lastSeenAt} riêng thay cho {@code createdAt}/{@code updatedAt} — đúng lý do
 * {@code UploadSession} không kế thừa. {@code lastSeenAt} phải được service tự cập nhật mỗi lần khách
 * quay lại (B6), không có {@code @LastModifiedDate} nào làm hộ.
 *
 * <p><b>KHÔNG implement WorkspaceScopedEntity</b>: không có cột {@code workspaceId}. Quyền truy cập
 * luôn xác minh gián tiếp qua {@code ShareLink.workspaceId}.
 *
 * <p><b>{@code tokenHash} UNIQUE TOÀN CỤC</b> (không theo từng share link) — F08 A7: lookup PHẢI đi
 * qua {@code findByShareLinkIdAndTokenHash}, không bao giờ {@code findByTokenHash} một mình, để một
 * token mint cho share A không bao giờ được chấp nhận trên share B.
 */
@Entity
@Table(name = "\"GuestSession\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GuestSession {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"shareLinkId\"", nullable = false, columnDefinition = "text")
    private String shareLinkId;

    /** sha256(token thô) — token thô chỉ trả về client đúng một lần, trong response body (F08 A2). */
    @Column(name = "\"tokenHash\"", nullable = false, columnDefinition = "text")
    private String tokenHash;

    @Column(nullable = false, columnDefinition = "text")
    private String name;

    @Column(nullable = false, columnDefinition = "text")
    private String email;

    @Column(name = "\"userAgent\"", columnDefinition = "text")
    private String userAgent;

    // Set từ service qua Clock tiêm được (F05 A9) — không dùng LocalDateTime.now() trần để giữ test
    // xác định. lastSeenAt phải được service cập nhật lại mỗi lần khách quay lại (B6).
    @Column(name = "\"firstSeenAt\"", nullable = false)
    private LocalDateTime firstSeenAt;

    @Column(name = "\"lastSeenAt\"", nullable = false)
    private LocalDateTime lastSeenAt;

    @Column(name = "\"emailVerifiedAt\"")
    private LocalDateTime emailVerifiedAt;

    /**
     * F08-6 / {@code V9__guest_session_expiry.sql} — sau mốc này token của session hết tác dụng.
     * Quyết định sản phẩm của user (vòng review 5); trước đó token guest sống VĨNH VIỄN vì bảng gốc
     * không có cột nào cho hạn.
     *
     * <p><b>Hết hạn KHÔNG có nghĩa là hàng bị xoá.</b> {@code GuestSession} là bản ghi tác giả của
     * comment và quyết định duyệt (Giai đoạn C), và hai FK trong V1 baseline khiến việc xoá nó vừa phá
     * dữ liệu vừa nổ — xem phần cuối {@code V9__guest_session_expiry.sql}. Hạn chỉ được ép ở
     * {@code GuestSessionServiceImpl.resolveGuestForWrite}, đúng khuôn {@code isUnlocked} lọc
     * {@code ShareLinkUnlock.expiresAt}.
     *
     * <p>Cửa sổ CỐ ĐỊNH tính từ lúc tạo, không trượt theo {@code lastSeenAt}: một token được dùng đều
     * mỗi ngày mà tự gia hạn mãi thì đúng bằng không có hạn — tức mất sạch thứ user vừa yêu cầu.
     */
    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;
}
