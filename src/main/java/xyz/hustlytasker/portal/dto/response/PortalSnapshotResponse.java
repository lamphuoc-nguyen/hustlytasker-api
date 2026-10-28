package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.portal.pdf.PortalBillingInfo;
import xyz.hustlytasker.portal.util.PortalTaskStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * msg#8–13 — toàn bộ thứ trang portal của khách nhìn thấy trong một lần gọi.
 *
 * <p><b>DTO cắt ngắn có chủ đích, cùng kỷ luật {@code ShareContentResponse} của F08 B6.</b> Danh sách
 * những gì KHÔNG có ở đây quan trọng hơn những gì có:
 *
 * <ul>
 *   <li><b>{@code assigneeId} / tên người được giao</b> — msg#11 ghi thẳng "assignee null". F08 B6 đã cắt
 *       {@code uploaderId} vì cùng lý do; ở F09 nó còn nặng hơn vì đây là danh tính một nhân viên thật
 *       giao cho internet ẩn danh.</li>
 *   <li><b>Mọi cột tiền của Task</b> ({@code wageVND}, {@code profitVND}, {@code jobPriceUSD},
 *       {@code exchangeRate}) — lương và biên lợi nhuận là chuyện nội bộ. Số tiền khách cần thấy nằm ở
 *       hoá đơn, nơi nó đã được chốt.</li>
 *   <li><b>{@code framePassword} / {@code frameUsername} / {@code frameNote}</b> — credential.
 *       {@code TaskFieldMasker} của F04 tồn tại vì đúng thứ này từng rò ra cho người trong workspace;
 *       khách còn ở xa hơn thế một bậc.</li>
 *   <li><b>{@code status} thô</b> — chỉ có {@link PortalTaskStatus} suy ra. Từ vựng A2…A7 là quy trình
 *       nội bộ của team, không phải thứ khách được đọc.</li>
 *   <li><b>{@code notes_vi} / {@code notes_en} / {@code submissionFolder} / {@code collectFilesLink}</b> —
 *       ghi chú và thư mục làm việc nội bộ.</li>
 * </ul>
 *
 * <p>Hoá đơn chỉ mang phần khách phải trả và thông tin thanh toán ĐÃ LỌC — msg#11
 * "invoices (bank whitelist)", xem {@link PortalBillingInfo}. {@code filePath} KHÔNG có mặt: đó là đường
 * dẫn lưu trữ nội bộ, khách tải qua endpoint PDF của cụm 5 chứ không tự dựng URL.
 *
 * <p><b>Đối chiếu với một hoá đơn PDF thật</b> (INV-2026-273, do người dùng cung cấp 2026-08-27): số
 * khách nhìn thấy là RATE/AMOUNT của dòng hoá đơn — tức GIÁ BÁN — chứ không phải {@code wageVND} (tiền
 * trả editor) hay {@code profitVND}. Điều đó xác nhận danh sách chặn ở trên: giấu ba cột tiền của Task
 * khỏi portal là ĐÚNG cho mắt khách, và hoàn toàn không mâu thuẫn với việc kế toán/tính lương nội bộ vẫn
 * phải giữ đủ cả ba — chúng nằm ở hai bề mặt khác nhau, không phải hai mức chi tiết của cùng một bề mặt.
 *
 * <p><b>🚫 KHÔNG có {@code taxAmount}/{@code taxPercent}, và đây là quyết định sản phẩm — A13, user chốt
 * 2026-08-27: nghiệp vụ này KHÔNG áp thuế.</b> Hoá đơn thật xác nhận: chỉ có {@code Subtotal $45.00} rồi
 * thẳng tới {@code Total Due $45.00}, không một dòng thuế nào. Hai cột đó tồn tại trên bảng
 * {@code Invoice} vì schema legacy khai sẵn ({@code NOT NULL DEFAULT 0}) và luôn mang giá trị 0 — chúng
 * là cột chết, không phải tính năng chưa dùng tới.
 *
 * <p>⚠️ <b>Hệ quả cho Giai đoạn E (dựng PDF):</b> template hoá đơn <b>không được</b> vẽ dòng thuế. Một
 * template "đầy đủ" theo bản năng sẽ in {@code Tax: $0.00} — thứ tờ hoá đơn thật không có, và là một thay
 * đổi thứ-khách-nhìn-thấy mà §1.1 cấm.
 */
@Builder
public record PortalSnapshotResponse(
        List<PortalTask> tasks,
        List<PortalInvoice> invoices,
        /**
         * Payroll period round B (plan §2.5, §10.3: the client sees period names, because invoices go by period) — the payroll
         * periods of the tasks and invoices in this snapshot, newest first. Until round B this field was the new-request
         * wizard's picker (the link's workspaces): that list is {@link #workspaces} now.
         */
        List<PortalPeriod> periods,
        /**
         * msg#39 picker of the new-request wizard — the link's ACTIVE workspaces, newest first ({@code periods} before round
         * B). {@code submitClientRequest.workspaceId} must be one of these ids.
         */
        List<PortalWorkspace> workspaces,
        /** msg#39 "brand" picker — the link's own client first (parentId null), then its sub-clients. */
        List<PortalBrand> brands,
        /** Velox (VX-D20): the agency's portal look — see {@link PortalAppearanceView}. */
        PortalAppearanceView appearance,
        /** VX-D28: what this link lets its holder do, so the portal hides what the server would refuse. */
        PortalAccessView access
) {

    /** Viewer = neither; Commenter = comment; Approver = both (the link's role, VX-D28). */
    public record PortalAccessView(boolean canComment, boolean canApprove) {
    }

    /**
     * Payroll period round B — a payroll period the client sees on its tasks/invoices: id, the agency's label for it, and
     * the workspace it belongs to. No status, dates or money: how the agency runs its payroll is internal.
     */
    @Builder
    public record PortalPeriod(
            String id,
            String name,
            String workspaceId
    ) {
    }

    /**
     * A workspace a new request can be filed under (the {@code PortalPeriod} of before round B). Name only — no cycle,
     * member or marketplace fields: the client picks a label, and {@code workspaceId} is all {@code submitClientRequest}
     * takes.
     */
    @Builder
    public record PortalWorkspace(
            String id,
            String name
    ) {
    }

    /** A brand a request can be for: the link's client or one of its sub-clients. CRM-only fields stay out. */
    @Builder
    public record PortalBrand(
            Integer id,
            String name,
            Integer parentId,
            /**
             * CRM "Receive requests" switch ({@code Client.acceptsRequests}). Lets the portal disable "New
             * request" up front instead of failing on send — {@code ClientTaskRequestService#submit} still
             * enforces it (the root being off blocks every brand under it).
             */
            boolean acceptsRequests
    ) {
    }

    @Builder
    public record PortalTask(
            String id,
            String title,
            PortalTaskStatus status,
            boolean needsYourAction,
            /** V103 — the due moment, ISO-8601 with Z; an all-day one is the end of {@code deadlineDate} in its zone. */
            java.time.Instant deadline,
            boolean deadlineAllDay,
            String deadlineTimeZone,
            java.time.LocalDate deadlineDate,
            /** Link xem sản phẩm — chính là {@code /r/{slug}} của F08 nếu Task đã được gửi khách. */
            String productLink,
            String clientFeedback,
            LocalDateTime clientReviewedAt,
            String workspaceId,
            Integer clientId,
            /** The latest output as sent to the client — null while the task hasn't reached the client, or has no output. */
            PortalDeliverable deliverable,
            /** Payroll period round B — the task's period (its name is in {@code periods}); null = none. */
            String payrollPeriodId
    ) {
    }

    /** A deliverable card's media: version, size, upload date and a signed poster for a ready video. */
    @Builder
    public record PortalDeliverable(
            int versionNumber,
            Long sizeBytes,
            String mediaKind,
            Integer durationMs,
            LocalDateTime uploadedAt,
            String playbackId,
            String thumbnailToken
    ) {
    }

    /**
     * Velox (VX-D20): how the agency set its portal to look — name/logo for the top bar, accent, the theme a first visit
     * opens in, and the home header's visibility. Always present (defaults when the agency set nothing).
     *
     * <p>{@code hideProductMark} (OC F1, BG6 white-label): true ⇒ the portal shows no HustlyTasker mark anywhere — no
     * "Sent via / Powered by HustlyTasker", and the neutral mark (when {@code showAgencyBranding} is off) must not be
     * the HustlyTasker logo. Same rule as the plan gate: every agency before billing is enforced; after that a plan
     * with {@code WHITE_LABEL} that isn't locked.
     */
    @Builder
    public record PortalAppearanceView(
            String agencyName,
            String logoUrl,
            String accent,
            String theme,
            boolean showProjectHeader,
            boolean headerCollapsed,
            boolean showAgencyBranding,
            boolean hideProductMark
    ) {
    }

    @Builder
    public record PortalInvoice(
            String id,
            String invoiceNumber,
            LocalDateTime issueDate,
            LocalDateTime dueDate,
            /** Cột Subtotal trên hoá đơn — lấy từ {@code Invoice.subtotalAmount} đã chốt lúc phát hành,
             * KHÔNG tự cộng lại từ các dòng: cộng lại sẽ ra 0 khi hoá đơn chưa có dòng nào và hiện ra
             * cạnh một Total Due khác 0, thứ khách nhìn là thấy sai ngay. */
            BigDecimal subtotal,
            BigDecimal totalDue,
            /**
             * Đơn vị tiền của {@code totalDue}. **Không được bỏ**: hoá đơn thật in "$45.00" kèm dòng
             * "Change your CURRENCY ----> USD", nên một con số trần không đơn vị trên bề mặt thanh toán
             * là mơ hồ theo đúng cái nghĩa đắt tiền. Lấy từ {@code billingSnapshot.currency}.
             */
            String currency,
            String status,
            /** msg#11 "bank whitelist" — 6 trường đã lọc, KHÔNG phải khối jsonb thô. */
            PortalBillingInfo billing,
            /**
             * Các dòng của hoá đơn — khối DESCRIPTION / QTY / RATE / AMOUNT trên tờ hoá đơn thật.
             * Không có dòng thì khách chỉ thấy một số tổng không giải thích được là tiền gì.
             */
            List<PortalInvoiceItem> items,
            boolean downloadable,
            String workspaceId,
            Integer clientId,
            /** Payroll period round B (V85) — the period the invoice bills (null = none) and its current name. */
            String payrollPeriodId,
            String payrollPeriodName,
            // ---- Invoice editor (2026-10-17, V99): the sheet as edited and frozen at issue. Every field null on invoices
            // issued before, where the portal renders exactly what it rendered until then. ----
            /** The heading; null = "Invoice". */
            String title,
            /** The label next to the due date; null = "Due". */
            String dueDateLabel,
            String poReference,
            String notes,
            String terms,
            /** An http(s) link, validated at issue; null = none. */
            String paymentLink,
            BigDecimal discountPercent,
            /** The invoice-level discount applied; 0/null = no row. */
            BigDecimal discountAmount,
            BigDecimal taxPercent,
            /** 0/null = no tax row (A13). */
            BigDecimal taxAmount,
            /**
             * The "Less Deposit" figure, exactly as the PDF prints it ({@code portal.pdf.InvoiceFigures.printedDeposit}: the
             * deposit recorded at issue when the figures add up with it, else the printed gap); 0 = no deposit row. Null only
             * when the invoice has no subtotal/total.
             */
            BigDecimal depositApplied,
            /** The decimals the amounts are rounded to for {@link #currency}: 0 for the dong, 2 otherwise. */
            Integer currencyScale,
            /** The BILL TO block frozen at issue; null on invoices issued before. */
            PortalParty billTo,
            /** The issuer block frozen at issue (name = the snapshot's issuerName, QA R3 VQ-07). */
            PortalParty issuer
    ) {
    }

    /** Invoice editor (V99) — a name / address / email block of an issued invoice, read from its frozen snapshots. */
    @Builder
    public record PortalParty(String name, String address, String email) {
    }

    /**
     * Một dòng hoá đơn — đối chiếu 1:1 với cột DESCRIPTION / QTY / RATE / AMOUNT của tờ hoá đơn thật.
     *
     * <p><b>{@code taskId} cố ý KHÔNG có mặt.</b> Cột đó tồn tại trên {@code InvoiceItem} và nối dòng
     * hoá đơn với một Task, nhưng không diagram nào cho khách thấy mối nối đó, và bịa ra một liên kết
     * mới trên bề mặt thanh toán là thêm ý nghĩa mà bản gốc không có (§1.1). Nếu sau này có yêu cầu thật
     * "bấm vào dòng hoá đơn để xem deliverable", thêm nó khi đó — có chủ đích.
     */
    @Builder
    public record PortalInvoiceItem(
            String description,
            Integer quantity,
            /** Cột RATE trên hoá đơn. */
            BigDecimal unitPrice,
            /** Cột AMOUNT trên hoá đơn (already net of the line discount). */
            BigDecimal amount,
            /** Invoice editor (V99) — per-line discount in percent; null = none. */
            BigDecimal discountPercent,
            /** Invoice editor (V99) — the heading of the group the line prints under; null = none. */
            String groupLabel
    ) {
    }
}
