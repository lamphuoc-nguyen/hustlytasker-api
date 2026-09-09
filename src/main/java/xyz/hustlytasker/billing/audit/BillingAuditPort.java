package xyz.hustlytasker.billing.audit;

/**
 * Cổng ghi {@code AuditLog} cho module {@code billing} — {@code portal} implement (chủ bảng). Luôn
 * {@code workspaceId = null} (D2 mục 4: sự kiện cấp profile). Best-effort: adapter không ném; caller đã bọc.
 */
public interface BillingAuditPort {

    void record(String profileId, String actorUserId, String action, String targetType, String targetId);
}
