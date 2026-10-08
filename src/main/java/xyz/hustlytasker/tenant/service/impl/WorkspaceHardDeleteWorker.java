package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

/**
 * OC E1c (OPEN_ITEMS N19 phần cron, chọn (a) 2026-09-23) — <b>xoá cứng MỘT workspace và ghi dòng audit của nó trong cùng một
 * transaction</b>: không có audit thì không xoá, xoá hỏng thì không có audit.
 *
 * <h2>Vì sao là bean riêng</h2>
 * {@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces} gọi method này từ vòng lặp của nó; {@code @Transactional} chỉ có hiệu lực
 * khi lời gọi đi qua proxy của một bean KHÁC (khuôn {@code ReviewUploadJanitorWorker}). {@code REQUIRES_NEW}: mỗi workspace một
 * transaction, một workspace hỏng không kéo theo workspace khác.
 *
 * <h2>Event dọn dẹp KHÔNG ở trong transaction này — cố ý</h2>
 * {@code WorkspaceHardDeletedEvent} vẫn phát TRƯỚC, ngoài transaction, từ vòng lặp. Ba listener đồng bộ (task/payroll/finance) dọn
 * từng phần và tự commit từng lệnh; {@code TaskEventListener} còn bỏ qua task có {@code Rating} (FK RESTRICT duy nhất trên
 * {@code Task}) bằng cách bắt lỗi ngay tại lệnh xoá. Kéo event vào đây thì lệnh xoá task chưa flush, chỗ bắt lỗi vô dụng, Postgres
 * huỷ cả transaction ⇒ workspace có một task được đánh giá sẽ không bao giờ xoá được (javadoc cạnh listener đó nói đúng điều này).
 * Hệ quả chấp nhận: audit hỏng ⇒ workspace còn nhưng phần listener đã dọn thì không quay lại — y như hôm nay khi lệnh xoá
 * workspace hỏng vì FK RESTRICT; đêm sau listener chạy lại trên dữ liệu đã sạch rồi xoá.
 *
 * <h2>Thứ tự: xoá → flush → audit TRẦN</h2>
 * Luật {@code AuditLogService} (P7 F1): mất vết (xoá cứng) + trong transaction ⇒ TRẦN. {@code flush()} để vi phạm FK nổ TRƯỚC khi
 * ghi audit — xoá hỏng thì không có dòng "đã xoá cứng" cho một workspace còn sống. {@code record()} là {@code REQUIRES_NEW}: nó ném
 * ⇒ transaction này rollback ⇒ workspace còn. Cửa sổ còn lại (audit đã commit, commit của transaction này hỏng sau flush) cùng hình
 * dạng hai chỗ {@code finance} của OC D4 — chấp nhận.
 *
 * <h2>⚠️ {@code workspaceId = null} — không phải quên</h2>
 * Dòng audit ghi trong transaction RIÊNG, SAU khi transaction này đã {@code DELETE} hàng {@code Workspace} nhưng chưa commit. Nếu
 * truyền id thật, kiểm FK {@code AuditLog_workspaceId_fkey} của câu INSERT phải {@code FOR KEY SHARE} đúng hàng đó ⇒ chờ khoá của
 * transaction này, còn transaction này chờ chính thread đang gọi ⇒ <b>treo vĩnh viễn</b> (Postgres không thấy chu trình vì phía
 * giữ khoá đang rảnh). Giá trị cuối cùng vốn đã là {@code null} ({@code V12} SET NULL); {@code targetId} + {@code profileId}
 * ({@code V14}) vẫn nói đủ workspace nào của profile nào. Ghim ở {@code WorkspaceHardDeleteAuditIntegrationTest} (audit thật,
 * timeout thread riêng).
 *
 * <p>Lịch sử vết audit này (F16 D7 thêm vế ghi BẢNG; bẫy {@code ON DELETE CASCADE} và {@code V12}/G6; bản sao {@code AUTH_AUDIT}
 * giữ {@code name}/{@code memberCount}) — xem javadoc {@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces}.
 */
@Component
@RequiredArgsConstructor
public class WorkspaceHardDeleteWorker {

    private final WorkspaceRepository workspaceRepository;
    private final AuditPort tenantAuditPort;

    /**
     * @return {@code true} nếu đã xoá; {@code false} nếu workspace không còn (đường khác đã xoá). Ngoại lệ (FK RESTRICT, audit hỏng)
     *         ném ra SAU khi transaction đã rollback — caller bắt từng workspace.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean deleteAndAudit(String workspaceId, String profileId) {
        Workspace workspace = workspaceRepository.findById(workspaceId).orElse(null);
        if (workspace == null) {
            return false;
        }
        workspaceRepository.delete(workspace);
        workspaceRepository.flush();
        // actorUserId = null: cron không có người thực hiện ("workspaceId SYSTEM khi cron" trên class diagram).
        tenantAuditPort.record(null, profileId, null, "workspace.hard_deleted", "Workspace", workspaceId);
        return true;
    }
}
