package xyz.hustlytasker.finance.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.repository.PaymentRepository;
import xyz.hustlytasker.tenant.event.WorkspaceHardDeletedEvent;

/**
 * F14 checklist §5/Giai đoạn C — quyết định "xoá, không mồ côi" cho lỗ hổng
 * {@code Invoice_workspaceId_fkey ON DELETE SET NULL} nêu ở đó.
 *
 * <p><b>Khác {@code PayrollWorkspaceEventListener} (F13) ở ĐỘNG CƠ, giống ở CƠ CHẾ.</b> FK của
 * {@code Payroll}/{@code MonthlyBonus} (và {@code PayrollLock} trước khi V86 xoá bảng đó) là {@code RESTRICT} — không dọn thì hard-delete
 * workspace THẤT BẠI. FK của {@code Invoice}/{@code Payment} KHÔNG chặn gì (Invoice là {@code SET NULL},
 * Payment không có FK nào tới Workspace) — hard-delete vẫn thành công dù không có listener này. Nhưng
 * không dọn thì {@code Invoice.workspaceId} bị null hoá âm thầm, để lại một hàng
 * {@code implements WorkspaceScopedEntity} mà không finder nào theo {@code workspaceId} còn với tới được —
 * tệ hơn bị chặn, vì lỗi không ồn ào ở đâu cả. {@code BillingProfile} không có cột {@code workspaceId}
 * (Profile-scoped) nên không thuộc phạm vi listener này, cùng tiền lệ {@code BonusConfig} của F13.
 *
 * <p>Deliberately KHÔNG {@code @Transactional} — cùng lý do {@code PayrollWorkspaceEventListener}:
 * {@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces} publish event này rồi xoá {@code Workspace} ngay
 * trong CÙNG transaction gọi. Mỗi {@code deleteByWorkspaceId} dưới đây phải commit độc lập
 * ({@code SimpleJpaRepository}, không có transaction bao ngoài ở đây) để chạy XONG trước khi câu xoá
 * workspace tới lượt — nếu không, thứ tự đảo ngược sẽ khiến {@code workspaceId} đã bị null hoá trước khi
 * {@code deleteByWorkspaceId} kịp tìm thấy hàng nào để xoá.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FinanceWorkspaceEventListener {

    /**
     * Payroll period round B (V85): {@code Invoice_payrollPeriodId_fkey} is ON DELETE RESTRICT, so the workspace's invoices
     * must be gone BEFORE {@code PayrollWorkspaceEventListener} deletes its periods. Listeners without {@code @Order} run
     * last ({@code LOWEST_PRECEDENCE}), so this one runs first. Nothing else needs finance to wait: {@code Task.invoiceId}
     * and {@code InvoiceItem.taskId} are SET NULL either way.
     */
    public static final int ORDER = 0;

    private final InvoiceRepository invoiceRepository;
    private final PaymentRepository paymentRepository;

    @EventListener
    @Order(ORDER)
    public void onWorkspaceHardDeleted(WorkspaceHardDeletedEvent event) {
        String workspaceId = event.getWorkspaceId();
        log.info("[EVENT] Cleaning finance rows for hard-deleted workspace {}", workspaceId);

        // InvoiceItem tự xoá theo (ON DELETE CASCADE từ InvoiceItem_invoiceId_fkey) khi Invoice bị xoá.
        invoiceRepository.deleteByWorkspaceId(workspaceId);
        paymentRepository.deleteByWorkspaceId(workspaceId);

        log.info("[EVENT] Finance rows cleared for workspace {} (InvoiceItem cascades automatically)", workspaceId);
    }
}
