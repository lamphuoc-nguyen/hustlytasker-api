package xyz.hustlytasker.tenant.audit;

/**
 * F16 D7 — port phía {@code tenant} để ghi một dòng {@code AuditLog} thật.
 *
 * <h2>Vì sao phải là port, không gọi thẳng {@code portal.audit.AuditLogService}</h2>
 * {@code payroll}, {@code finance} và {@code crm} đều gọi thẳng {@code portal::audit}, nên phản xạ
 * đầu tiên là làm y hệt. Với {@code tenant} thì KHÔNG ĐƯỢC: {@code portal} đã khai
 * {@code tenant::entity}/{@code tenant::repository}/{@code tenant::service} trong
 * {@code allowedDependencies} của nó, nên một cạnh {@code tenant -> portal::audit} sẽ đóng vòng
 * {@code tenant <-> portal} — thứ Spring Modulith từ chối thẳng bất kể cấu hình NamedInterface, và
 * {@code ModulithTest} đỏ ngay. Ba module kia không gặp chuyện này vì {@code portal} không phụ thuộc
 * module nào trong số chúng.
 *
 * <p>Nên chiều bị đảo lại: {@code tenant} khai interface, {@code portal} — module SỞ HỮU
 * {@code AuditLog} — cung cấp bean implement ({@code portal.audit.TenantAuditPortAdapter}). Cạnh biên
 * dịch duy nhất là {@code portal -> tenant::audit}, cùng chiều với cạnh đã có, nên không vòng nào bị
 * đóng. Đây là dependency-inversion port thứ ba của dự án, cùng khuôn
 * {@code task.rank.MonthlyRankQuery} (F13 D1) và {@code portal.invoice.InvoicePortalQuery} (F14 D1).
 *
 * <p>Nguyên tắc A1 (F05) vẫn nguyên vẹn: {@code tenant} KHÔNG ghi vào bảng của {@code portal} — nó
 * gọi qua một cổng hẹp, và người thật sự chạy câu {@code INSERT} vẫn là {@code portal}.
 *
 * <p><b>Caller (cập nhật 2026-09-04, P6 Giai đoạn C — trước đó câu này ghi "có đúng MỘT"):</b>
 * <ul>
 *   <li>{@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces} → {@code workspace.hard_deleted}
 *       — <b>bọc</b> vì P7 F1 vế (b) (cron không {@code @Transactional}), kèm dòng SLF4J dự phòng.</li>
 *   <li>{@code ProfileServiceImpl.recordProfileAudit} → {@code profile.soft_deleted} /
 *       {@code profile.restored} — <b>bọc</b> vì vế (a) (hàng {@code Profile} còn nguyên,
 *       {@code deletedAt}/{@code status} tự kể). Đây là hai action đầu tiên của {@code tenant} đi
 *       trục {@code profileId} với {@code workspaceId = null}, thứ {@code V14} (P7) mở đường.</li>
 * </ul>
 * Nếu {@code tenant} cần ghi thêm loại audit khác, thêm ý nghĩa vào đây — đừng mở
 * {@code portal::entity}/{@code portal::repository} cho {@code tenant}.
 */
public interface TenantAuditPort {

    /**
     * Ghi một dòng {@code AuditLog}. Tham số khớp 1-1 với {@code AuditLogService.record}, kể cả
     * {@code workspaceId} và {@code profileId} nullable (P7 D12 — chữ ký lên 6 tham số cùng lượt).
     *
     * <p><b>Best-effort là trách nhiệm của CALLER, không phải của adapter.</b> Adapter không nuốt
     * exception — nó chỉ uỷ quyền. Caller (cron hard-delete) tự bọc try/catch, vì ở đó mới biết
     * "một dòng audit hỏng không được phép chặn cả lượt quét", còn ở đây thì không.
     */
    void record(String workspaceId, String profileId, String actorUserId,
                String action, String targetType, String targetId);
}
