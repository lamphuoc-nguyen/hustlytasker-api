package xyz.hustlytasker.notification.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * Một dòng thông báo trong chuông của MỘT người dùng. Đối chiếu {@code V1__baseline.sql:929}.
 *
 * <p><b>Lịch sử map:</b> F03 chỉ map 9/14 cột (đủ để ghi thông báo mời workspace) và ghi chú rằng phần parity
 * còn lại thuộc một pha sau. F12 (Giai đoạn B) LÀ pha đó — {@code taskId}, {@code metadata},
 * {@code pushSentAt}, {@code emailSentAt} được thêm ở đây. Việc "di dời package tenant.notification sang
 * module notification" mà file này từng ghi TODO(P7) đã xong từ F03 A6; đừng đọc comment cũ rồi đi dời lần nữa.
 *
 * <p><b>{@code avatarUrl} CỐ Ý KHÔNG map.</b> Bảng baseline có 14 cột, class diagram F12 chỉ vẽ 13 — cột thiếu
 * đúng là {@code avatarUrl}, và không method nào trong diagram đọc hay ghi nó. Cùng lý lẽ F09/F11 đã dùng cho
 * các cột không được diagram yêu cầu: map một cột không có người đọc chỉ tạo ra một field luôn null mà ai đó
 * sau này phải tự hỏi vì sao. Ghi lại ở đây để không bị tưởng là bỏ sót.
 *
 * <p><b>{@code metadata} map nhưng CHƯA có người đọc.</b> Diagram vẽ field này trên {@code Notification} nên
 * F12 map nó; {@code buildTemplateParams} của digest KHÔNG dùng nó (nội dung email dựng lại từ
 * {@code title}/{@code body} đã render sẵn lúc tạo — xem checklist §1). Đây là "map vì diagram vẽ", không phải
 * "map vì có tính năng cần".
 *
 * <p><b>Hai vòng đời độc lập trên cùng một dòng</b> (state diagram F12 §4): {@code isRead}/{@code isArchived}
 * là vòng đời ĐỌC/LƯU TRỮ, {@code emailSentAt} là vòng đời GỬI EMAIL. Không transition nào đọc/ghi cả hai —
 * một thông báo có thể bị lưu trữ khi {@code emailSentAt} vẫn null (cửa sổ digest chưa chạy tới). Vì đường
 * realtime và cron digest chạy đua nhau trên {@code emailSentAt}, mọi lần ghi cột đó phải đi qua CAS
 * {@code NotificationRepository.claimForEmail} (UPDATE ... WHERE emailSentAt IS NULL), KHÔNG đọc-rồi-save.
 *
 * <p><b>KHÔNG extends BaseEntity:</b> bảng này chỉ có {@code createdAt}, không có {@code updatedAt}. Extends
 * BaseEntity ở đây từng gây SchemaManagementException lúc chạy test thật (ddl-auto=validate phát hiện cột
 * {@code updatedAt} không tồn tại).
 *
 * <p><b>KHÔNG implements WorkspaceScopedEntity</b> — thông báo thuộc về một NGƯỜI, không thuộc một workspace
 * (bảng không có cột {@code workspaceId}). {@code WorkspaceScopedRepositoryTest} lọc theo đúng interface đó
 * nên repository của entity này tự động nằm ngoài phạm vi quét, không cần khai báo miễn trừ ở đâu cả.
 */
@Entity
@Table(name = "\"Notification\"", schema = "public")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "type", nullable = false)
    private NotificationType type;

    @Column(name = "title", nullable = false, columnDefinition = "text")
    private String title;

    @Column(name = "body", nullable = false, columnDefinition = "text")
    private String body;

    @Column(name = "\"actorId\"", columnDefinition = "text")
    private String actorId;

    /**
     * F12 — Task sinh ra thông báo này, nếu có. Khoá thô (không {@code @ManyToOne}) đúng kỷ luật
     * {@code Task.workspaceId} của F05 R1: module {@code notification} không được biết về module {@code task}.
     * Cần cho phép dedup của cron hạn chót (msg#5-6) — "đã báo TASK_DEADLINE_APPROACHING cho task này chưa"
     * không trả lời được nếu chỉ có {@code userId}+{@code type}.
     */
    @Column(name = "\"taskId\"", columnDefinition = "text")
    private String taskId;

    /**
     * F12 — jsonb thô, map thành {@code String} + {@code @JdbcTypeCode(SqlTypes.JSON)} đúng tiền lệ
     * {@code Invoice.billingSnapshot}/{@code ReviewComment}. Chưa có người đọc trong pha này (xem javadoc class).
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata", columnDefinition = "jsonb")
    private String metadata;

    /**
     * F12 — mốc đã đẩy web push. D3 chốt web push là KHOẢNG TRỐNG có tên của pha này (không build
     * {@code PushSubscription}/{@code WebPushLib}), nên cột này được map mà KHÔNG có ai ghi vào — map vì
     * diagram vẽ, không vì có tính năng cần. Đừng suy ra "web push đã xong" từ sự tồn tại của field này.
     */
    @Column(name = "\"pushSentAt\"")
    private LocalDateTime pushSentAt;

    /**
     * F12 — mốc đã gửi email cho thông báo này. {@code null} = chưa gửi, và đó là điều kiện tuyển của CẢ
     * đường realtime ({@code claimForEmail}) lẫn cron digest ({@code findUndeliveredForDigest}). Xem javadoc
     * class về kỷ luật CAS.
     */
    @Column(name = "\"emailSentAt\"")
    private LocalDateTime emailSentAt;

    @Builder.Default
    @Column(name = "\"isRead\"", nullable = false)
    private boolean isRead = false;

    @Builder.Default
    @Column(name = "\"isArchived\"", nullable = false)
    private boolean isArchived = false;

    @CreatedDate
    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
