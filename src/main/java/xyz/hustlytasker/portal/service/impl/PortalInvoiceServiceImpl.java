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
        IssuedInvoiceSnapshot snapshot = IssuedInvoiceSnapshot.read(i.billingSnapshot(), objectMapper);
        PortalBillingInfo billing = snapshot.billing();
        PortalSnapshotResponse.PortalInvoice.PortalInvoiceBuilder b = PortalSnapshotResponse.PortalInvoice.builder()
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
                // V99: the issuer block from the same frozen snapshot the PDF prints (never the live agency profile).
                .issuer(snapshot.issuerName() == null && snapshot.issuerAddress() == null && snapshot.issuerEmail() == null
                        ? null
                        : PortalSnapshotResponse.PortalParty.builder().name(snapshot.issuerName())
                                .address(snapshot.issuerAddress()).email(snapshot.issuerEmail()).build());
        // V99: the edited sheet — read by key from the two snapshots, like the bank whitelist; null before V99.
        InvoicePortalQuery.Sheet sheet = i.sheet();
        // V99: the deposit row exactly as the PDF prints it (one rule, InvoiceFigures), and the currency's rounding.
        b.depositApplied(money(xyz.hustlytasker.portal.pdf.InvoiceFigures.printedDeposit(i.subtotalAmount(),
                        sheet == null ? null : sheet.discountAmount(), sheet == null ? null : sheet.taxAmount(),
                        sheet == null ? null : sheet.depositApplied(), i.totalDue())))
                .currencyScale(xyz.hustlytasker.portal.pdf.InvoiceFigures.scaleOf(billing == null ? null : billing.currency()));
        if (sheet != null) {
            xyz.hustlytasker.portal.pdf.IssuedClientSnapshot billTo =
                    xyz.hustlytasker.portal.pdf.IssuedClientSnapshot.read(sheet.clientSnapshot(), objectMapper);
            b.title(sheet.title())
                    .dueDateLabel(sheet.dueDateLabel())
                    .poReference(sheet.poReference())
                    .notes(sheet.notes())
                    .terms(sheet.terms())
                    .paymentLink(sheet.paymentLink())
                    .discountPercent(money(sheet.discountPercent()))
                    .discountAmount(money(sheet.discountAmount()))
                    .taxPercent(money(sheet.taxPercent()))
                    .taxAmount(money(sheet.taxAmount()))
                    .billTo(billTo == null ? null : PortalSnapshotResponse.PortalParty.builder()
                            .name(billTo.name()).address(billTo.address()).email(billTo.email()).build());
        }
        return b.build();
    }

    private PortalSnapshotResponse.PortalInvoiceItem toItem(InvoicePortalQuery.InvoiceItemView it) {
        return PortalSnapshotResponse.PortalInvoiceItem.builder()
                .description(it.description())
                .quantity(it.quantity())
                .unitPrice(money(it.unitPrice()))
                .amount(money(it.amount()))
                .discountPercent(money(it.discountPercent()))
                .groupLabel(it.groupLabel())
                .build();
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
