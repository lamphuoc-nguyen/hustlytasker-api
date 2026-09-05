package xyz.hustlytasker.user.audit;

/**
 * P8 Giai đoạn B (2026-09-05) — port phía {@code user} để ghi một dòng {@code AuditLog} thật.
 *
 * <h2>Vì sao phải là port, không gọi thẳng {@code portal.audit.AuditLogService}</h2>
 * {@code payroll}, {@code finance} và {@code crm} gọi thẳng {@code portal::audit}, nên phản xạ đầu
 * tiên là làm y hệt. Với {@code user} thì KHÔNG ĐƯỢC, cùng lý do đã làm {@code tenant} phải đi
 * đường vòng (F16 D7): {@code portal} đã khai {@code user::entity} và {@code user::repository}
 * trong {@code allowedDependencies} của nó từ F11, nên cạnh {@code user -> portal::audit} sẽ đóng
 * vòng {@code user <-> portal} — thứ Spring Modulith từ chối thẳng bất kể cấu hình NamedInterface.
 *
 * <p>Nên chiều bị đảo lại: {@code user} khai interface, {@code portal} — module SỞ HỮU bảng
 * {@code AuditLog} — cung cấp bean implement ({@code portal.audit.UserAuditPortAdapter}). Cạnh
 * biên dịch duy nhất là {@code portal -> user::audit}, cùng chiều với hai cạnh đã có từ F11, nên
 * không vòng nào bị đóng. Đây là dependency-inversion port thứ TƯ của dự án, cùng khuôn
 * {@code task.rank.MonthlyRankQuery} (F13 D1), {@code portal.invoice.InvoicePortalQuery} (F14 D1)
 * và {@code tenant.audit.TenantAuditPort} (F16 D7).
 *
 * <p>⚠️ {@code user} bị phụ thuộc bởi SÁU module (auth, finance, notification, payroll, portal,
 * task). Nó là đáy của đồ thị phụ thuộc, nên mọi cạnh đi RA khỏi nó đều có nguy cơ đóng vòng —
 * không chỉ riêng cạnh sang {@code portal}. Nhu cầu "user cần gọi sang module khác" sau này phải
 * đi qua port, mặc định, chứ không phải sau khi thấy {@code ModulithTest} đỏ.
 *
 * <p>Nguyên tắc A1 (F05) vẫn nguyên vẹn: {@code user} KHÔNG ghi vào bảng của {@code portal} — nó
 * gọi qua một cổng hẹp, và người thật sự chạy câu {@code INSERT} vẫn là {@code portal}.
 *
 * <p><b>Caller (2026-09-05):</b>
 * <ul>
 *   <li>{@code UserServiceImpl.updateMyProfile} → {@code user.profile_updated} — <b>bọc</b> vì
 *       luật P7 F1 vế (a): hàng {@code User} còn nguyên sau thao tác, không có gì bị xoá, nên mất
 *       một dòng audit không làm mất vết. Đúng điều mục B4 của checklist P8 đã ghi sẵn.</li>
 * </ul>
 */
public interface UserAuditPort {

    /**
     * Ghi một dòng {@code AuditLog}. Tham số khớp 1-1 với {@code AuditLogService.record}, kể cả
     * {@code workspaceId} và {@code profileId} nullable (P7 D12).
     *
     * <p><b>Best-effort là trách nhiệm của CALLER, không phải của adapter</b> — cùng hợp đồng
     * {@code TenantAuditPort} đã ghi. Adapter không nuốt exception, nó chỉ uỷ quyền.
     *
     * <p>⚠️ Với hành động cấp {@code User} thì <b>cả hai trục tenant đều {@code null}</b>: một
     * người dùng sửa nickname của chính mình không thuộc workspace nào và không thuộc profile nào
     * — họ có thể là thành viên của nhiều profile cùng lúc. Đây là dòng audit đầu tiên của dự án
     * không có trục tenant nào cả; {@code AuditLog.workspaceId} và {@code profileId} đều nullable
     * nên nó cắm được, nhưng bộ lọc theo workspace/profile của P7 sẽ KHÔNG thấy nó. Đó là đúng:
     * hành động này không thuộc về tenant nào để mà lọc.
     */
    void record(String workspaceId, String profileId, String actorUserId,
                String action, String targetType, String targetId);
}
