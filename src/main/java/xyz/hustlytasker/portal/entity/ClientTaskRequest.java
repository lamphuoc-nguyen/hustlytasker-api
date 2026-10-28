package xyz.hustlytasker.portal.entity;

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
 * F09 · yêu cầu công việc mới do khách gửi qua portal (cụm 4, msg#34-44). Đối chiếu
 * {@code V1__baseline.sql:574}.
 *
 * <p><b>Đây KHÔNG phải một Task.</b> Khách tạo ra một *yêu cầu* ở trạng thái {@code NEW}; việc biến nó
 * thành {@code Task} thật là của <b>F10 · Client request inbox</b>, và dấu vết là cột {@code taskId}
 * (nullable, chỉ được điền lúc F10 duyệt). F09 chỉ ghi hàng này rồi báo cho OWNER/ADMIN — quyết định
 * A12 đã cố ý gạt {@code createTaskViaToken} (đường cho khách tạo thẳng Task) ra khỏi bản đầu, vì nó
 * không có mặt trong sequence nên không ai biết nó được gác thế nào.
 *
 * <p>{@code status} là enum native Postgres {@code ClientRequestStatus}
 * ({@code NEW, REVIEWING, ACCEPTED, REJECTED}) ⇒ phải có {@code @JdbcTypeCode(NAMED_ENUM)}. F06 đã trả giá
 * cho bài học này: viết hằng enum thẳng vào JPQL khiến Hibernate cast sang tên kiểu <i>viết thường</i>
 * trong khi kiểu thật có nháy kép, và mọi CAS trả 500 {@code type "..." does not exist}. Truyền enum bằng
 * tham số, đừng nhúng literal vào JPQL.
 *
 * <p>⚠️ {@code viaShareLinkId} là {@code text} <b>không có FK</b> (đã liệt kê toàn bộ FK của bảng này:
 * chỉ có {@code clientId} và {@code taskId}). Postgres sẽ không bắt được tham chiếu treo — tầng ứng dụng
 * phải tự kiểm. Cùng hình dạng nợ kỹ thuật với {@code ReviewActivity.type} của F07.
 */
@Entity
@Table(name = "\"ClientTaskRequest\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientTaskRequest extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    /** Nullable ở DB ({@code ON DELETE SET NULL}) dù khách gửi qua link luôn có client. */
    @Column(name = "\"clientId\"")
    private Integer clientId;

    /** Không FK — xem javadoc class. */
    @Column(name = "\"viaShareLinkId\"", columnDefinition = "text")
    private String viaShareLinkId;

    @Builder.Default
    @Column(name = "\"submittedVia\"", nullable = false, columnDefinition = "text")
    private String submittedVia = "SHARE_LINK";

    @Column(name = "title", nullable = false, columnDefinition = "text")
    private String title;

    @Column(name = "\"videoList\"", columnDefinition = "text")
    private String videoList;

    @Column(name = "\"desiredType\"", columnDefinition = "text")
    private String desiredType;

    /**
     * V103 (deadline time zones) — the deadline the client asked for, as a UTC moment (same rules as {@code Task.deadline}:
     * an all-day wish is 23:59:59 of that local day in {@link #desiredDeadlineTimeZone}). Copied into the task on accept.
     */
    @Column(name = "\"desiredDeadline\"")
    private LocalDateTime desiredDeadline;

    @Builder.Default
    @Column(name = "\"desiredDeadlineAllDay\"", nullable = false)
    private Boolean desiredDeadlineAllDay = false;

    /** IANA zone the client's wish was read in; null reads as Asia/Ho_Chi_Minh. */
    @Column(name = "\"desiredDeadlineTimeZone\"", columnDefinition = "text")
    private String desiredDeadlineTimeZone;

    @Column(name = "\"rawFootage\"", columnDefinition = "text")
    private String rawFootage;

    @Column(name = "\"collectFile\"", columnDefinition = "text")
    private String collectFile;

    @Column(name = "\"bRoll\"", columnDefinition = "text")
    private String bRoll;

    @Column(name = "refs", columnDefinition = "text")
    private String refs;

    @Column(name = "\"submitFolder\"", columnDefinition = "text")
    private String submitFolder;

    @Column(name = "script", columnDefinition = "text")
    private String script;

    @Column(name = "notes", columnDefinition = "text")
    private String notes;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "status", nullable = false, columnDefinition = "\"ClientRequestStatus\"")
    private ClientRequestStatus status = ClientRequestStatus.NEW;

    @Column(name = "\"reviewedById\"", columnDefinition = "text")
    private String reviewedById;

    @Column(name = "\"reviewedAt\"")
    private LocalDateTime reviewedAt;

    @Column(name = "\"rejectionNote\"", columnDefinition = "text")
    private String rejectionNote;

    /** Điền bởi F10 khi yêu cầu được duyệt thành Task thật. F09 luôn để null. */
    @Column(name = "\"taskId\"", columnDefinition = "text")
    private String taskId;
}
