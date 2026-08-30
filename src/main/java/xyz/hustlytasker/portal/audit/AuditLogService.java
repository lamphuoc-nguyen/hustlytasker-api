package xyz.hustlytasker.portal.audit;

/**
 * D3 (F13 checklist, 2026-08-30) — cổng ghi DUY NHẤT vào {@code AuditLog}. {@code portal} sở hữu bảng
 * này (xem javadoc {@link xyz.hustlytasker.portal.entity.AuditLog}); mọi module khác muốn ghi audit
 * PHẢI gọi qua đây, không được mở {@code portal::entity}/{@code portal::repository} rồi tự
 * {@code save()} — đúng nguyên tắc A1 của F05 ("chỉ module sở hữu mới ghi bảng của nó"), cùng khuôn
 * {@code ClientRequestActionsServiceImpl.accept} gọi {@code TaskService.createTask} thay vì tự viết
 * {@code Task} (F10 A1).
 *
 * <p>{@code payroll} là caller ĐẦU TIÊN — 4 hành động:
 * {@code payroll.bonus_calculated}, {@code payroll.bonus_reverted}, {@code payroll.payment_confirmed},
 * {@code payroll.payment_reverted} (hai cái sau đổi tên khỏi {@code payroll.locked}/
 * {@code payroll.unlocked} mà diagram vẽ — D3's sub-finding: neither touches {@code PayrollLock}).
 */
public interface AuditLogService {

    /**
     * @param workspaceId nullable — một số hành động audit không gắn với đúng 1 workspace, cùng cột
     *                     {@code AuditLog.workspaceId} vốn cũng nullable.
     * @param actorUserId người thực hiện hành động (admin bấm nút), map vào {@code AuditLog.actorUserId}.
     * @param action      chuỗi tự do dạng {@code "module.event"}, ví dụ {@code "payroll.bonus_calculated"}.
     * @param targetType  loại đối tượng bị tác động — khác nhau theo hành động (vd {@code "PayrollLock"}
     *                    cho bonus_calculated, {@code "Payroll"} cho payment_confirmed).
     * @param targetId    id của đối tượng bị tác động, nullable nếu hành động không gắn 1 đối tượng đơn.
     */
    void record(String workspaceId, String actorUserId, String action, String targetType, String targetId);
}
