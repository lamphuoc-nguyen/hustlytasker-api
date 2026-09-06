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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * F11 · đọc bảng {@code AuditLog} baseline, để {@code getTaskActivityFeed} gộp sự kiện hệ thống (giao việc,
 * đổi trạng thái, ...) vào cùng dòng thời gian với {@link TaskComment}. Đối chiếu
 * {@code V1__baseline.sql:442}. Entity Java đầu tiên map bảng này trong cả dự án — F01-F10 ghi audit hoàn
 * toàn qua logger {@code AUTH_AUDIT} (dòng text trong log file), chưa từng có dòng nào thật sự INSERT vào đây.
 *
 * <p><b>F13 (2026-08-30, D3) là writer THẬT ĐẦU TIÊN.</b> F11 A1 khi đó chỉ chốt phần ĐỌC và để ngỏ câu hỏi
 * "có module nào bắt đầu ghi thật hay không" như một quyết định phạm vi riêng — đây là quyết định đó.
 * {@code portal} vẫn là module SỞ HỮU và là nơi DUY NHẤT gọi {@code AuditLogRepository.save(...)} trực tiếp;
 * module khác (như {@code payroll}) ghi audit qua {@link xyz.hustlytasker.portal.audit.AuditLogService}
 * (NamedInterface {@code portal::audit}), không phụ thuộc thẳng vào entity/repository này — giữ nguyên tắc
 * A1 của F05 "chỉ module sở hữu mới ghi bảng của nó". Xem {@code F13_PAYROLL_CHECKLIST.md} §1 D3.
 *
 * <p><b>{@code id} là {@code bigint}/sequence, KHÔNG PHẢI {@code text} UUID</b> — khác mọi entity còn lại của
 * dự án này. Copy nhầm {@code GenerationType.UUID} từ một entity khác sẽ compile sạch và chỉ vỡ lúc insert.
 *
 * <h2>P7 Giai đoạn A (2026-09-03) — map ĐỦ 13 cột, thay cho 7 cột của F11</h2>
 *
 * F11 cố ý bỏ 5 cột vì một feed bình luận chỉ cần nhãn sự kiện. P7 dựng đường ĐỌC audit thật, nên cả 5 cột
 * đó quay lại, cộng {@code profileId} mới của {@code V14}:
 *
 * <ul>
 *   <li><b>{@code beforeData}/{@code afterData}</b> ({@code jsonb}) — sequence diagram msg#17 vẽ
 *       {@code redactSensitive} che {@code password}/{@code token}/{@code secret}, và đây là hai cột duy
 *       nhất có thể chứa những thứ đó. Không map thì {@code redactSensitive} là code chết ngay khi viết.
 *   <li><b>{@code ipAddress}/{@code userAgent}</b> — class diagram vẽ, thuộc về một trang audit thật.
 *   <li><b>{@code userId}</b> — bảng có CẢ {@code actorUserId} lẫn {@code userId}, hai cột {@code text}
 *       riêng biệt cùng nghĩa "ai". Map để đường đọc thấy đủ những gì bảng chứa.
 *   <li><b>{@code profileId}</b> — cột MỚI ({@code V14__auditlog_profileid.sql}), trục tenant thứ hai.
 * </ul>
 *
 * <p><b>⚠️ Bốn cột đầu (không kể {@code profileId}) HÔM NAY LUÔN {@code null}, và đó là có chủ ý.</b>
 * {@code AuditLogService.record(...)} không nhận chúng, nên không điểm ghi nào điền. Quyết định {@code Q-P7-3}
 * (2026-09-03) tách bạch: P7 mở đường ĐỌC và mở rộng PHẠM VI của dòng audit ({@code profileId} — thứ quyết
 * định ai được đọc), nhưng KHÔNG mở rộng NỘI DUNG của nó — đó là việc riêng, ghi ở {@code OPEN_ITEMS}. Ai
 * thấy bốn cột này rỗng thì đừng kết luận là mapping hỏng; đường ghi chưa tồn tại. Xem
 * {@code P7_AUDIT_LOG_CHECKLIST.md} §4B và {@code HISTORY_CODE_REVIEWS.md} §13.3.
 *
 * <h2>Hai trục tenant, và hệ quả cho lá chắn chống rò dữ liệu</h2>
 *
 * Entity này {@code implements WorkspaceScopedEntity}, nên {@code WorkspaceScopedRepositoryTest} bắt MỌI
 * truy vấn nhiều dòng phải lọc theo {@code workspaceId}. Truy vấn theo trục {@code profileId} cố ý KHÔNG
 * làm vậy ⇒ phải đánh dấu {@code @CrossWorkspaceQuery} kèm lý do, nếu không build đỏ. Đó là bài toán
 * hai-trục mà {@code OPEN_ITEMS} N16 mô tả, và {@code AuditLog} là bảng đầu tiên mang cả hai trục cùng lúc.
 *
 * <p><b>{@code profileId} đứng NGOÀI cascade của {@code workspaceId}.</b> {@code V12} đã hạ
 * {@code AuditLog_workspaceId_fkey} xuống {@code ON DELETE SET NULL}, nên một vết audit sống sót hard-delete
 * workspace sẽ mất {@code workspaceId} nhưng GIỮ {@code profileId} — nhiều ngữ cảnh hơn trước, không phải
 * tình cờ (P7 D13). {@code profileId} không có FK, cùng lý do nêu trong header {@code V14}.
 */
@Entity
@Table(name = "\"AuditLog\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuditLog implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", updatable = false, nullable = false)
    private Long id;

    @Column(name = "\"workspaceId\"", columnDefinition = "text")
    private String workspaceId;

    /**
     * P7 D11 — trục tenant thứ hai ({@code V14}). Nullable: 7 điểm ghi chỉ cầm {@code workspaceId} và
     * resolve ngược qua {@code Workspace.profileId}, cột đó cũng nullable (F13 D9 / F14 §0). Nhánh thiếu
     * ghi {@code null} và đi tiếp — audit không được chặn nghiệp vụ. Phía đọc fail closed.
     */
    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Column(name = "\"actorUserId\"", columnDefinition = "text")
    private String actorUserId;

    /** Cột thứ hai cùng nghĩa "ai", tách biệt với {@code actorUserId}. Chưa writer nào điền — xem javadoc lớp. */
    @Column(name = "\"userId\"", columnDefinition = "text")
    private String userId;

    @Column(name = "action", nullable = false, columnDefinition = "text")
    private String action;

    @Column(name = "\"targetType\"", nullable = false, columnDefinition = "text")
    private String targetType;

    @Column(name = "\"targetId\"", columnDefinition = "text")
    private String targetId;

    /** jsonb nullable — trạng thái trước hành động. Đích của {@code redactSensitive}. Chưa writer nào điền. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"beforeData\"", columnDefinition = "jsonb")
    private String beforeData;

    /** jsonb nullable — trạng thái sau hành động. Đích của {@code redactSensitive}. Chưa writer nào điền. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"afterData\"", columnDefinition = "jsonb")
    private String afterData;

    /** Chưa writer nào điền — xem javadoc lớp. */
    @Column(name = "\"ipAddress\"", columnDefinition = "text")
    private String ipAddress;

    /** Chưa writer nào điền — xem javadoc lớp. */
    @Column(name = "\"userAgent\"", columnDefinition = "text")
    private String userAgent;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
