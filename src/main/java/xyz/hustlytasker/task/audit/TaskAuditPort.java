package xyz.hustlytasker.task.audit;

/**
 * AF G (2026-09-14) — port phía {@code task} để ghi một dòng {@code AuditLog} thật.
 *
 * <p>Cùng lý do và cùng khuôn với {@code tenant.audit.TenantAuditPort} (F16 D7) và {@code user.audit.UserAuditPort} (P8 B):
 * {@code portal} đã khai {@code task::entity}/{@code task::repository}/{@code task::util}/{@code task::service}/{@code task::dto-*}
 * trong {@code allowedDependencies} của nó, nên một cạnh {@code task -> portal::audit} sẽ đóng vòng {@code task <-> portal} và
 * {@code ModulithTest} đỏ ngay. Chiều bị đảo: {@code task} khai interface, {@code portal} — module SỞ HỮU {@code AuditLog} —
 * cung cấp bean implement ({@code portal.audit.TaskAuditPortAdapter}). Cạnh biên dịch duy nhất là {@code portal -> task::audit},
 * cùng chiều với cạnh đã có.
 *
 * <p>Nguyên tắc A1 (F05) nguyên vẹn: {@code task} không ghi vào bảng của {@code portal}; người chạy {@code INSERT} vẫn là {@code portal}.
 *
 * <p><b>Caller:</b> {@code PricingRuleServiceImpl} ({@code pricing_rule.created/updated/deleted/set_default} — tên action khớp
 * {@code pricing-rule-actions.ts} hệ cũ vì nó là dữ liệu bộ lọc P7, P8-12) và {@code PriceTemplateServiceImpl}
 * ({@code price_template.created/deleted} — hệ cũ không audit, Java thêm theo cùng khuôn tên). Các đường task khác vẫn dùng
 * logger {@code AUTH_AUDIT} (F04-12); không chuyển chúng sang đây trong lượt này.
 *
 * <p><b>Best-effort là trách nhiệm của caller:</b> adapter không nuốt exception. {@code AuditLogService.record} là
 * {@code REQUIRES_NEW} (P7-15) nên caller bọc try/catch được và một dòng audit hỏng không kéo rollback nghiệp vụ (P7 F1).
 */
public interface TaskAuditPort {

    /** Tham số khớp 1-1 với {@code AuditLogService.record} (P7 D12 — 6 tham số, {@code workspaceId}/{@code profileId} nullable). */
    void record(String workspaceId, String profileId, String actorUserId,
                String action, String targetType, String targetId);
}
