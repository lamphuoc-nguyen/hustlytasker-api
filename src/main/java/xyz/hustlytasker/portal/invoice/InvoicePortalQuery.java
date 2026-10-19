package xyz.hustlytasker.portal.invoice;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * D1 (F14 checklist, 2026-08-30) — port phía {@code portal}. {@code Invoice}/{@code InvoiceItem} thật đã
 * dời sang module {@code finance}, module duy nhất ghi vào chúng ({@code createInvoiceRecord}/
 * {@code voidInvoice}); {@code portal} chỉ khai interface đọc-only này, {@code finance} cung cấp bean
 * implement (xem {@code xyz.hustlytasker.finance.invoice.InvoicePortalQueryAdapter}). Cạnh biên dịch DUY
 * NHẤT là {@code finance -> portal::invoice} — không có cạnh ngược, nên không đóng vòng
 * {@code finance <-> portal} dù {@code finance} cũng gọi {@code portal::audit} (hai cạnh đó cùng một
 * chiều: cả hai đều là {@code finance} phụ thuộc VÀO một NamedInterface của {@code portal}).
 *
 * <p>Đây là dependency-inversion port THỨ HAI của dự án, cùng hình dạng {@code task.rank.MonthlyRankQuery}
 * (F13 D1) — KHÔNG "đơn giản hoá" bằng cách xoá interface này và cho {@code finance} implement thẳng trong
 * package {@code portal.invoice}: đó chính là vòng lặp mà pattern này tồn tại để tránh.
 *
 * <p><b>{@link InvoiceView#status()} là {@code String}</b> (tên enum), không phải
 * {@code finance.entity.InvoiceStatus} — {@code portal} không được phép phụ thuộc {@code finance::entity},
 * và bản thân {@code PortalSnapshotResponse.PortalInvoice.status()} (DTO khách) cũng đã là {@code String}
 * từ trước F14 (F09), nên đây không phải một hạ cấp thông tin.
 *
 * <p>Ba call site trước F14 (nay đọc qua interface này thay vì {@code InvoiceRepository}/
 * {@code InvoiceItemRepository} trực tiếp): {@code PortalSnapshotServiceImpl.build} (F09 msg#9),
 * {@code PortalInvoiceServiceImpl.requireInvoiceInScope} (F09 msg#49), {@code PortalInvoiceServiceImpl.loadForPdf}
 * (F09 msg#52).
 *
 * <p>Invoice editor (2026-10-17, V99): {@link InvoiceView#sheet()} carries what the admin edited on the sheet (title, labels,
 * notes, discount, tax, the deposit actually taken, the BILL TO snapshot) and {@link InvoiceItemView} its per-line discount
 * and position. Null / absent on invoices issued before V99 — every reader renders them exactly as before.
 */
public interface InvoicePortalQuery {

    /**
     * F09 B7 (msg#9) — hoá đơn mà một token client portal nhìn thấy, lọc theo CẢ HAI chiều của
     * {@code ShareLinkScope}. Giữ nguyên ngữ nghĩa {@code InvoiceRepository.findPortalInvoicesByWorkspaceIdIn}
     * trước khi port này tồn tại, kể cả điểm nullable của {@code workspaceId} — xem javadoc adapter.
     */
    List<InvoiceView> findPortalInvoicesByWorkspaceIdIn(Collection<String> workspaceIds,
                                                         Collection<Integer> clientIds);

    /**
     * F09 msg#49 — nạp đúng MỘT hoá đơn theo id, không lọc phạm vi (caller tự kiểm qua
     * {@link InvoiceView#clientId()}/{@link InvoiceView#workspaceId()}, giữ nguyên cách
     * {@code PortalInvoiceServiceImpl.requireInvoiceInScope} đã làm trước khi port này tồn tại).
     */
    Optional<InvoiceView> findById(String invoiceId);

    /**
     * F09 B7 — các dòng của một TẬP hoá đơn, nạp một lần rồi gom theo {@link InvoiceItemView#invoiceId()}
     * ở tầng gọi. Giữ nguyên ngữ nghĩa {@code InvoiceItemRepository.findByInvoiceIdIn} (ordered by position on the sheet).
     */
    List<InvoiceItemView> findItemsByInvoiceIdIn(Collection<String> invoiceIds);

    /**
     * View đọc-only của một {@code Invoice}, đúng tập trường mà code phía {@code portal} từng đọc trực
     * tiếp từ entity trước F14 D1 — không phải một bản sao đầy đủ 20 cột.
     */
    record InvoiceView(
            String id,
            String invoiceNumber,
            Integer clientId,
            String workspaceId,
            LocalDateTime issueDate,
            LocalDateTime dueDate,
            BigDecimal subtotalAmount,
            BigDecimal totalDue,
            /** Tên enum {@code finance.entity.InvoiceStatus} — xem javadoc interface vì sao là String. */
            String status,
            String filePath,
            /** jsonb thô, đã đông cứng lúc phát hành — {@code PortalInvoiceServiceImpl.whitelistBilling}
             *  là nơi DUY NHẤT lọc nó xuống DTO khách. */
            String billingSnapshot,
            /** Payroll period round B (V85) — the period the invoice bills; null = none. */
            String payrollPeriodId,
            /**
             * That period's current name, resolved by the implementation within the invoice's OWN workspace only (a
             * period of any other workspace never resolves); null when {@link #payrollPeriodId()} is.
             */
            String payrollPeriodName,
            /** Invoice editor (V99) — the edited sheet; null on invoices issued before V99 (and in hand-built views). */
            Sheet sheet
    ) {

        /** The pre-round-B shape (no period) — kept so code that builds a view by hand (tests, PDFs) still reads as before. */
        public InvoiceView(String id, String invoiceNumber, Integer clientId, String workspaceId, LocalDateTime issueDate,
                           LocalDateTime dueDate, BigDecimal subtotalAmount, BigDecimal totalDue, String status,
                           String filePath, String billingSnapshot) {
            this(id, invoiceNumber, clientId, workspaceId, issueDate, dueDate, subtotalAmount, totalDue, status, filePath,
                    billingSnapshot, null, null, null);
        }

        /** The round-B shape (period, no sheet) — kept for the same reason. */
        public InvoiceView(String id, String invoiceNumber, Integer clientId, String workspaceId, LocalDateTime issueDate,
                           LocalDateTime dueDate, BigDecimal subtotalAmount, BigDecimal totalDue, String status,
                           String filePath, String billingSnapshot, String payrollPeriodId, String payrollPeriodName) {
            this(id, invoiceNumber, clientId, workspaceId, issueDate, dueDate, subtotalAmount, totalDue, status, filePath,
                    billingSnapshot, payrollPeriodId, payrollPeriodName, null);
        }
    }

    /**
     * Invoice editor (V99) — what the admin edited on the sheet beyond the figures F09 printed. Every field nullable: a
     * reader prints its pre-V99 default for a null ("INVOICE", "DUE DATE", no line).
     *
     * @param depositApplied the deposit actually taken ({@code Invoice.clientDepositDeducted}); null on rows that never
     *                       recorded it, where readers fall back to {@code subtotal − totalDue} as before
     * @param clientSnapshot jsonb thô ({@code Invoice.clientSnapshot}) — read only through {@code portal.pdf.IssuedClientSnapshot}
     */
    record Sheet(
            String title,
            String dueDateLabel,
            String poReference,
            String notes,
            String terms,
            String paymentLink,
            BigDecimal discountPercent,
            BigDecimal discountAmount,
            BigDecimal taxPercent,
            BigDecimal taxAmount,
            BigDecimal depositApplied,
            String clientSnapshot
    ) {
    }

    /** View đọc-only của một {@code InvoiceItem}. */
    record InvoiceItemView(
            String invoiceId,
            String description,
            Integer quantity,
            BigDecimal unitPrice,
            BigDecimal amount,
            /** Invoice editor (V99) — per-line discount in percent; null = none. */
            BigDecimal discountPercent,
            /** Invoice editor (V99) — position on the sheet (0 on lines issued before). */
            Integer sortOrder,
            /** Invoice editor (V99) — the heading of the group the line prints under; null = none. */
            String groupLabel
    ) {

        /** The pre-V99 shape, kept for hand-built views. */
        public InvoiceItemView(String invoiceId, String description, Integer quantity, BigDecimal unitPrice, BigDecimal amount) {
            this(invoiceId, description, quantity, unitPrice, amount, null, 0, null);
        }
    }
}
