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
 * dự án này. Copy nhầm {@code GenerationType.UUID} từ một entity khác sẽ compile sạch và chỉ vỡ lúc insert
 * (nhưng entity này không bao giờ insert — vỡ sẽ hiện ra ở test cố tình gọi {@code save()} nếu có ai viết một
 * cái, không phải ở runtime thật).
 *
 * <p><b>CỐ Ý KHÔNG map:</b> {@code beforeData`/`afterData} (jsonb — không có người đọc nào cần payload chi
 * tiết cho một nhãn sự kiện trên feed, chỉ cần {@code action}), {@code ipAddress}/{@code userAgent} (không
 * liên quan tới việc hiển thị một dòng hoạt động), và cột {@code userId} — bảng có CẢ {@code actorUserId} lẫn
 * {@code userId}, hai cột {@code text} riêng biệt cùng nghĩa "ai" trong baseline schema; vì chưa từng có code
 * nào ghi vào bảng này để biết cột nào thật sự được dùng, F11 chỉ map {@code actorUserId} (tên rõ nghĩa hơn)
 * và bỏ {@code userId} — không đoán, ghi lại sự trùng lặp ở đây để ai đó không tưởng là bỏ sót.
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

    @Column(name = "\"actorUserId\"", columnDefinition = "text")
    private String actorUserId;

    @Column(name = "action", nullable = false, columnDefinition = "text")
    private String action;

    @Column(name = "\"targetType\"", nullable = false, columnDefinition = "text")
    private String targetType;

    @Column(name = "\"targetId\"", columnDefinition = "text")
    private String targetId;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
