package xyz.hustlytasker.notification.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

// Việc "di dời package tenant.notification sang module notification" mà chỗ này từng ghi TODO(P7)
// ĐÃ XONG (F03 A6) — package tenant.notification không còn tồn tại, file này CHÍNH LÀ đích của lần dời
// đó. Đừng đọc comment cũ rồi đi dời lần nữa. Phần P7 CÒN nợ là parity đầy đủ, xem ngay dưới.
// Chỉ map tối thiểu cột F03 cần ghi (B0) — không phải parity đầy đủ mọi field/index của Notification
// thật (bell icon, real-time, đã đọc/lưu trữ...), việc đó thuộc P7.
// KHÔNG extends BaseEntity: bảng Notification thật (V1__baseline.sql) chỉ có createdAt, không có
// updatedAt — khác mọi entity khác trong tenant. Extends BaseEntity ở đây từng gây SchemaManagementException
// lúc chạy test thật (Hibernate validate mode phát hiện cột updatedAt không tồn tại).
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
