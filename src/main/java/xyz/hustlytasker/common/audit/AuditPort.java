package xyz.hustlytasker.common.audit;

/**
 * OC D11 (OPEN_ITEMS N23, 2026-09-22) — cổng ghi một dòng {@code AuditLog} thật, dùng chung cho MỌI module không được phép phụ
 * thuộc {@code portal::audit}.
 *
 * <h2>Vì sao là port, và vì sao nằm ở {@code common}</h2>
 * {@code portal} sở hữu bảng {@code AuditLog} và đã phụ thuộc {@code tenant}/{@code user}/{@code auth}/{@code task}/{@code billing},
 * nên cạnh {@code X -> portal::audit} từ bất kỳ module nào trong số đó đều ĐÓNG VÒNG — Spring Modulith từ chối thẳng bất kể
 * NamedInterface. Từ F16 D7 tới AF G, mỗi module gặp chuyện này lại chép một port riêng ({@code TenantAuditPort},
 * {@code UserAuditPort}, {@code AuthAuditPort}, {@code BillingAuditPort}, {@code TaskAuditPort}) và {@code portal} implement năm
 * adapter giống hệt nhau. {@code common} không phụ thuộc ai, mọi module đã phụ thuộc {@code common::*}, nên một interface ở đây
 * và MỘT adapter ({@code portal.audit.AuditPortAdapter}) thay cả năm. {@code payroll}/{@code finance}/{@code crm} vẫn gọi thẳng
 * {@code portal.audit.AuditLogService} vì chiều đó không vòng — không bắt họ đổi.
 *
 * <p>Nguyên tắc A1 (F05) nguyên vẹn: không module nào ghi vào bảng của {@code portal}; người chạy câu {@code INSERT} vẫn là
 * {@code portal}.
 *
 * <h2>Hợp đồng</h2>
 * <ul>
 *   <li>Tham số khớp 1-1 với {@code AuditLogService.record} (P7 D12 — sáu tham số, {@code workspaceId} và {@code profileId}
 *       nullable: hành động cấp tài khoản như {@code auth.password_changed}/{@code user.profile_updated} để cả hai {@code null};
 *       hành động cấp profile như {@code billing.*}/{@code profile.*} để {@code workspaceId = null}).</li>
 *   <li><b>Best-effort là trách nhiệm của CALLER</b>, không phải của adapter — adapter không nuốt exception. Caller quyết
 *       bọc hay để trần theo luật P7 F1 (javadoc {@code AuditLogService}): mất vết + trong transaction ⇒ trần, còn lại ⇒ bọc.</li>
 *   <li>{@code AuditLogService.record} là {@code REQUIRES_NEW} — dòng audit commit riêng; xem javadoc ở đó về đánh đổi.</li>
 * </ul>
 *
 * <p><b>Caller theo module (chuyển từ năm port cũ, hành vi không đổi):</b> {@code tenant} — {@code WorkspaceServiceImpl}
 * (đổi tên, hard-delete cron), {@code ProfileServiceImpl}, {@code ProfileMembershipServiceImpl}, {@code WorkspaceSettingsServiceImpl};
 * {@code user} — {@code UserServiceImpl.updateMyProfile}; {@code auth} — {@code AuthServiceImpl} (đổi mật khẩu, đóng vai),
 * {@code UserAdminServiceImpl}; {@code billing} — {@code SubscriptionServiceImpl}, {@code BillingAdminServiceImpl}
 * (luôn {@code workspaceId = null}); {@code task} — {@code PricingRuleServiceImpl}, {@code PriceTemplateServiceImpl}.
 */
public interface AuditPort {

    void record(String workspaceId, String profileId, String actorUserId,
                String action, String targetType, String targetId);

    /**
     * Same row, plus what changed: {@code beforeData}/{@code afterData} land in the {@code AuditLog} columns of the same
     * name (the audit-log page shows them, redacted). Either may be null. Status automation v2 (spec 7.1): one row per
     * changed workspace setting, "from -> to".
     */
    void record(String workspaceId, String profileId, String actorUserId,
                String action, String targetType, String targetId,
                java.util.Map<String, Object> beforeData, java.util.Map<String, Object> afterData);
}
