package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.portal.pdf.InvoicePdfData;
import xyz.hustlytasker.portal.pdf.IssuedInvoicePdf;
import xyz.hustlytasker.portal.pdf.IssuedInvoiceSnapshot;
import xyz.hustlytasker.portal.pdf.PortalBillingInfo;
import xyz.hustlytasker.portal.service.PortalInvoiceService;
import xyz.hustlytasker.portal.service.ShareLinkScope;

import java.math.BigDecimal;
import java.util.List;

/**
 * F09 · <b>chủ sở hữu DUY NHẤT của mọi phép ánh xạ hoá đơn → DTO khách.</b>
 *
 * <p>Danh sách trên trang (msg#9) và tờ PDF (msg#52) đi qua đúng method này, cố ý: nếu whitelist thông
 * tin ngân hàng ở hai đường khác nhau thì sớm muộn một đường sẽ lộ thứ đường kia đã chặn — và không test
 * nào của đường còn lại đỏ. Đây là chính cái hình dạng lỗi mà `HISTORY_CODE_REVIEWS.md` §2.5 gọi là
 * "một luật thực thi ở một đường, để ngỏ ở đường kia".
 *
 * <p>F14 D1 (2026-08-30): đọc {@code Invoice}/{@code InvoiceItem} qua {@link InvoicePortalQuery}
 * ({@code finance} module implement) thay vì {@code InvoiceRepository}/{@code InvoiceItemRepository}
 * trực tiếp — entity thật đã dời sang {@code finance}, xem javadoc {@link InvoicePortalQuery}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortalInvoiceServiceImpl implements PortalInvoiceService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final InvoicePortalQuery invoicePortalQuery;
    // Jackson 3 — Spring Boot 4.1 auto-config bean MVC dùng là tools.jackson, KHÔNG phải com.fasterxml
    // (vốn còn trên classpath chỉ vì jjwt-jackson). Inject nhầm thì compile sạch, context chết lúc boot.
    private final ObjectMapper objectMapper;

    @Override
    public InvoicePortalQuery.InvoiceView requireInvoiceInScope(ShareLinkScope scope, String invoiceId) {
        InvoicePortalQuery.InvoiceView invoice = invoicePortalQuery.findById(invoiceId).orElse(null);
        if (invoice == null
                || !scope.coversClient(invoice.clientId())
                || !scope.coversWorkspace(invoice.workspaceId())) {
            log.debug("portal.invoice.out_of_scope shareLinkId={} invoiceId={}", scope.shareLinkId(), invoiceId);
            throw new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE);
        }
        return invoice;
    }

    @Override
    public ServeDecision decideHowToServe(InvoicePortalQuery.InvoiceView invoice) {
        String path = invoice.filePath();
        boolean hasFile = path != null && !path.isBlank();
        boolean notVoid = !"VOID".equals(invoice.status());
        return (hasFile && notVoid) ? new ServeDecision(true, path) : new ServeDecision(false, null);
    }

    @Override
    public InvoicePdfData loadForPdf(InvoicePortalQuery.InvoiceView invoice) {
        // QA R3 VQ-07: the ONE stored-invoice → PDF mapping, shared with the admin route (IssuedInvoicePdf): issuer and bank
        // fields from the snapshot frozen at issue (IssuedInvoiceSnapshot — the same whitelist toPortalInvoice uses), never
        // the live agency profile (OC F1 printed AgencyBrandService.forWorkspace(...) here, so a renamed agency re-titled
        // every old invoice); VOID from the status. The renderer formats every figure to cents itself.
        return IssuedInvoicePdf.of(invoice, invoicePortalQuery.findItemsByInvoiceIdIn(List.of(invoice.id())),
                objectMapper);
    }

    @Override
    public void auditDownload(ShareLinkScope scope, InvoicePortalQuery.InvoiceView invoice, boolean generated) {
        AUDIT_LOG.info("event=PORTAL_INVOICE_DOWNLOADED invoiceId={} shareLinkId={} mode={}",
                invoice.id(), scope.shareLinkId(), generated ? "GENERATED" : "STORED");
    }

    @Override
    public PortalSnapshotResponse.PortalInvoice toPortalInvoice(InvoicePortalQuery.InvoiceView i,
                                                                 List<InvoicePortalQuery.InvoiceItemView> rawItems) {
        PortalBillingInfo billing = whitelistBilling(i.billingSnapshot());
        return PortalSnapshotResponse.PortalInvoice.builder()
                .id(i.id())
                .invoiceNumber(i.invoiceNumber())
                .issueDate(i.issueDate())
                .dueDate(i.dueDate())
                .subtotal(money(i.subtotalAmount()))
                .totalDue(money(i.totalDue()))
                .currency(billing == null ? null : billing.currency())
                .status(i.status())
                // msg#50: chỉ hoá đơn KHÔNG VOID mới có đường tắt tới file đã lưu.
                .downloadable(!"VOID".equals(i.status()))
                .billing(billing)
                .items(rawItems == null ? List.of() : rawItems.stream().map(this::toItem).toList())
                .workspaceId(i.workspaceId())
                .clientId(i.clientId())
                // Payroll period round B: the period the invoice bills, named inside its own workspace (InvoicePortalQuery).
                .payrollPeriodId(i.payrollPeriodId())
                .payrollPeriodName(i.payrollPeriodName())
                .build();
    }

    private PortalSnapshotResponse.PortalInvoiceItem toItem(InvoicePortalQuery.InvoiceItemView it) {
        return PortalSnapshotResponse.PortalInvoiceItem.builder()
                .description(it.description())
                .quantity(it.quantity())
                .unitPrice(money(it.unitPrice()))
                .amount(money(it.amount()))
                .build();
    }

    /**
     * msg#11 {@code invoices (bank whitelist)} — lọc {@code billingSnapshot} xuống đúng 6 trường khách
     * cần để chuyển tiền. Bốn trường bị chặn và lý do: xem {@link PortalBillingInfo}.
     *
     * <p><b>Đọc theo tên khoá, không map cả object.</b> Bind nguyên khối vào một record rồi trông cậy
     * Jackson bỏ phần thừa là để cửa mở: thêm một trường vào record là dữ liệu nội bộ chảy ra, và không
     * test nào đang chạy sẽ đỏ.
     *
     * <p>Snapshot hỏng hoặc null không được làm sập cả trang — hoá đơn vẫn hiện, chỉ thiếu khối ngân hàng.
     */
    private PortalBillingInfo whitelistBilling(String snapshotJson) {
        // QA R3 VQ-07: the key-by-key whitelist moved to IssuedInvoiceSnapshot (portal.pdf) so the admin PDF route reads the
        // snapshot through the very same code — still one whitelist, same six fields, same "unreadable ⇒ no bank block".
        return IssuedInvoiceSnapshot.read(snapshotJson, objectMapper).billing();
    }

    /**
     * Cột tiền của schema legacy là {@code numeric(65,30)} (mặc định Prisma, không phải quyết định tiền
     * tệ), nên đọc thẳng ra thì $45.00 thành {@code 45.000000000000000000000000000000}. Phát hiện khi
     * đối chiếu với hoá đơn thật INV-2026-273.
     *
     * <p><b>Cắt số 0 thừa, KHÔNG làm tròn</b> — làm tròn ở tầng hiển thị là bịa ra một quyết định tiền tệ
     * chưa ai đưa ra, và nếu dữ liệu có phần lẻ dưới cent thì tổng các dòng sẽ không khớp {@code totalDue},
     * do khách phát hiện. {@code stripTrailingZeros()} có thể trả scale âm ({@code 4.5E+1}) và Jackson
     * serialize đúng dạng đó, nên ép scale ≥ 0.
     */
    private static BigDecimal money(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }
}
