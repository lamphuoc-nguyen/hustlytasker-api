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
 * Bằng chứng rằng một trình duyệt đã mở khoá một {@link ClientShareLink} có đặt mật khẩu — H7 (F09-19),
 * bảng mới của {@code V13__client_share_link_unlock.sql}.
 *
 * <p><b>Vì sao bảng này ra đời muộn hơn cột nó phục vụ.</b> {@code ClientShareLink.passphraseHash} có
 * trong {@code V1__baseline.sql} và được map từ F09, nhưng <b>không service nào đọc nó</b>: suốt từ F09
 * tới F16, một link có đặt mật khẩu hoạt động y hệt link không đặt. Đó là H7, và mốc kích hoạt của nó
 * tới sớm hơn dự kiến — bảng giá 2026-09-02 bán "link duyệt có mật khẩu" trên cả ba gói (BG1), tức
 * tính năng bảo mật này được BÁN trước khi được thực thi.
 *
 * <p><b>Cùng hình dạng {@code review.entity.ShareLinkUnlock} một cách có chủ ý</b> — OPEN_ITEMS H7 chỉ
 * rõ "mô hình theo cụm {@code /unlock} sẵn có của F08, đừng phát minh cơ chế song song". Token opaque
 * trả cho khách đúng một lần, DB chỉ giữ {@code sha256(token)}, và thu hồi được vì nó là hàng thật chứ
 * không phải JWT stateless.
 *
 * <p><b>KHÔNG kế thừa {@code BaseEntity}</b>: chỉ có {@code createdAt}, không có {@code updatedAt} —
 * đúng khuôn {@link ClientShareLink} và {@code GuestSession}/{@code ShareLinkUnlock}. {@code ddl-auto:
 * validate} sẽ chết ngay lúc boot nếu thêm.
 *
 * <p><b>KHÔNG implement {@code WorkspaceScopedEntity}</b>: không có cột {@code workspaceId}; phạm vi
 * suy ra qua {@link ClientShareLink} cha, y như chính bảng cha.
 *
 * <p><b>{@code clientShareLinkId}, KHÔNG phải {@code shareLinkId}.</b> Tên cột dài hơn bản F08 là cố ý:
 * {@code portal/package-info.java} và {@code review/package-info.java} đều ghi "hai không gian token
 * tách biệt, không được lẫn", và một cột trùng tên ở hai bảng unlock là lời mời cho lần copy-paste đầu
 * tiên nối nhầm hai không gian đó.
 */
@Entity
@Table(name = "\"ClientShareLinkUnlock\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientShareLinkUnlock {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"clientShareLinkId\"", nullable = false, columnDefinition = "text")
    private String clientShareLinkId;

    /** sha256(token thô) — token thật chỉ tồn tại trong response của {@code POST .../unlock}. */
    @Column(name = "\"tokenHash\"", nullable = false, columnDefinition = "text")
    private String tokenHash;

    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
