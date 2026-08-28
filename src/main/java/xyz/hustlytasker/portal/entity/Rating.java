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
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * F09 · khách chấm sao một deliverable đã duyệt. Đối chiếu {@code V1__baseline.sql:1209}.
 *
 * <p><b>🐞 Bẫy tên cột — {@code clientId} ở bảng này KHÔNG phải một {@code Client}.</b> Nó là {@code text} và
 * FK trỏ {@code User(id)} ({@code Rating_clientId_fkey}, V1:4302), trong khi mọi cột {@code clientId} khác
 * trên bề mặt F09 đều là {@code integer} trỏ {@code Client(id)}. Nhãn trên class diagram — "+clientId null
 * qua link" — chỉ đọc được sau khi biết điều đó: chấm sao qua share link ⇒ không có {@code User} đăng nhập
 * ⇒ null. Đừng "sửa" kiểu cột này cho đồng bộ với các bảng khác.
 *
 * <p><b>Một lần duy nhất cho mỗi task</b>: {@code Rating_taskId_key} UNIQUE. State diagram nói rõ "chỉ 1
 * lần", và cạnh vào trạng thái {@code Rated} chỉ xuất phát từ {@code Approved} — tức <b>khách chỉ chấm sao
 * được thứ mình đã duyệt</b>, không phải thứ mình vừa yêu cầu sửa. Guard phải nằm ở tầng service: để
 * UNIQUE tự nổ sẽ thành 500 thô, đúng họ với F08-15.
 *
 * <p>Không kế thừa {@code BaseEntity}: bảng không có {@code updatedAt} (một lượt chấm sao không sửa được).
 */
@Entity
@Table(name = "\"Rating\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Rating implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"taskId\"", nullable = false, columnDefinition = "text")
    private String taskId;

    /** ⚠️ FK tới {@code User}, KHÔNG phải {@code Client} — xem javadoc class. Null khi chấm qua link. */
    @Column(name = "\"clientId\"", columnDefinition = "text")
    private String clientId;

    /** Nhân viên được chấm. FK {@code User(id)} {@code ON DELETE RESTRICT}. */
    @Column(name = "\"staffId\"", nullable = false, columnDefinition = "text")
    private String staffId;

    @Column(name = "\"creativeQuality\"", nullable = false)
    private BigDecimal creativeQuality;

    @Column(name = "responsiveness", nullable = false)
    private BigDecimal responsiveness;

    @Column(name = "communication", nullable = false)
    private BigDecimal communication;

    @Column(name = "\"qualitativeFeedback\"", columnDefinition = "text")
    private String qualitativeFeedback;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"workspaceId\"", columnDefinition = "text")
    private String workspaceId;

    /** {@code 'ACCOUNT'} (mặc định, nhân viên chấm) hoặc {@code 'SHARE_LINK'} (khách chấm qua portal). */
    @Builder.Default
    @Column(name = "\"ratedVia\"", nullable = false, columnDefinition = "text")
    private String ratedVia = "ACCOUNT";

    /** FK {@code ClientShareLink(id)} {@code ON DELETE SET NULL} — bảng của F09, không phải ShareLink. */
    @Column(name = "\"shareLinkId\"", columnDefinition = "text")
    private String shareLinkId;
}
