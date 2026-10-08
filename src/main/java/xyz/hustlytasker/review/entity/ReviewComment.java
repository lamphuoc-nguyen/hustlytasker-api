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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.BaseEntity;

import java.time.LocalDateTime;

/**
 * Một comment gắn theo timecode trên một {@link ReviewVersion}. Đối chiếu V1__baseline.sql.
 *
 * <p><b>KHÔNG implement {@code WorkspaceScopedEntity}</b>: bảng không có cột {@code workspaceId} —
 * đúng khuôn {@code UploadSession}. Quyền truy cập luôn xác minh gián tiếp qua
 * {@code ReviewVersion.workspaceId} của comment, không bao giờ tin thẳng {@code versionId} client gửi.
 *
 * <p><b>{@code comment_author_xor}</b> (constraint DB): đúng một trong hai, {@code authorId} (nhân
 * viên) hoặc {@code guestSessionId} (khách qua {@code /r/}) — không bao giờ cả hai, không bao giờ
 * không cái nào. F07 (phạm vi phiên này) chỉ tạo comment với {@code authorId}; nhánh
 * {@code guestSessionId} thuộc F08.
 *
 * <p><b>{@code comment_range_needs_timecode}</b>: có {@code durationMs} (comment theo một đoạn) thì
 * bắt buộc phải có {@code timecodeMs} (điểm bắt đầu) — không có "đoạn" mà không có "điểm bắt đầu".
 *
 * <p><b>{@code isInternal}</b> mặc định {@code true}: comment nội bộ, khách trên {@code /r/} không
 * thấy. F08 sẽ tạo comment với {@code isInternal=false} khi khách góp ý qua link chia sẻ.
 */
@Entity
@Table(name = "\"ReviewComment\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewComment extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "\"versionId\"", nullable = false)
    private String versionId;

    /** Reply cho một comment khác. {@code ON DELETE CASCADE} — xoá comment gốc thì xoá cả nhánh trả lời. */
    @Column(name = "\"parentId\"")
    private String parentId;

    @Column(nullable = false, columnDefinition = "text")
    private String body;

    /** Điểm neo trên timeline video, tính bằng mili-giây. Null = comment chung, không gắn thời điểm nào. */
    @Column(name = "\"timecodeMs\"")
    private Integer timecodeMs;

    /** Chỉ có khi comment neo vào một ĐOẠN thay vì một điểm — xem {@code comment_range_needs_timecode}. */
    @Column(name = "\"durationMs\"")
    private Integer durationMs;

    /** V47 (VX-E07) — the PDF page this comment (and its drawing) is on, from 1. Only on PDF versions. */
    @Column(name = "\"pageNumber\"")
    private Integer pageNumber;

    /** Toạ độ vẽ tay trên khung hình tại {@code timecodeMs} (vd hình chữ nhật khoanh vùng lỗi). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Object annotation;

    @Builder.Default
    @Column(name = "\"isInternal\"", nullable = false)
    private boolean internal = true;

    /** Đúng một trong {@code authorId}/{@code guestSessionId} — xem {@code comment_author_xor}. */
    @Column(name = "\"authorId\"")
    private String authorId;

    @Column(name = "\"guestSessionId\"")
    private String guestSessionId;

    @Column(name = "\"guestName\"")
    private String guestName;

    /** Link {@code /r/} mà khách đã dùng để vào, nếu comment này tạo qua đường đó. */
    @Column(name = "\"shareLinkId\"")
    private String shareLinkId;

    @Column(name = "\"resolvedAt\"")
    private LocalDateTime resolvedAt;

    @Column(name = "\"resolvedById\"")
    private String resolvedById;

    @Column(name = "\"editedAt\"")
    private LocalDateTime editedAt;

    /** Soft-delete: đúng khuôn Workspace/Task. {@code deletedAt != null} thì ẩn khỏi mọi danh sách. */
    @Column(name = "\"deletedAt\"")
    private LocalDateTime deletedAt;
}
