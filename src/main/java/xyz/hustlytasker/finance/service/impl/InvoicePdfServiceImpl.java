package xyz.hustlytasker.finance.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.finance.dto.request.GenerateInvoicePdfRequest;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.service.InvoicePdfService;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.portal.pdf.InvoicePdfData;
import xyz.hustlytasker.portal.pdf.InvoicePdfItem;
import xyz.hustlytasker.portal.pdf.InvoicePdfRenderer;
import xyz.hustlytasker.portal.pdf.IssuedInvoicePdf;
import xyz.hustlytasker.portal.pdf.PortalBillingInfo;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.List;
import java.util.Optional;

/**
 * F14 msg#31-40 — tái sử dụng {@link InvoicePdfRenderer} (bean {@code OpenPdfInvoiceRenderer} của
 * {@code portal}, qua {@code NamedInterface("pdf")}) thay vì dựng một OpenPDF layout thứ hai.
 *
 * <p><b>QA R3 VQ-07 (2026-10-09) — an issued invoice prints what was issued.</b> When the invoice number sent names a stored
 * invoice of the caller's workspace, the PDF is built from that row through {@link IssuedInvoicePdf#of} — the very mapping
 * the client portal uses: issuer and bank details from the snapshot frozen at issue (not the live agency profile), the
 * stored figures and lines, and VOID from the status (the web app sends no status, so a voided invoice used to come out as a
 * payable INVOICE). The payload's figures are then ignored. Only a number that names no stored invoice of this workspace
 * (msg#31's original use: a sheet rendered straight from a pdfPayload) is rendered from the payload as before, headed by the
 * workspace's agency (OC F1 D-OC-4 — never a name taken from the payload).
 */
@Service
@RequiredArgsConstructor
public class InvoicePdfServiceImpl implements InvoicePdfService {

    private final WorkspaceAccessService workspaceAccessService;
    private final InvoicePdfRenderer invoicePdfRenderer;
    private final xyz.hustlytasker.billing.service.AgencyBrandService agencyBrandService;
    private final InvoiceRepository invoiceRepository;
    private final InvoicePortalQuery invoicePortalQuery;
    // Jackson 3 (tools.jackson) — the bean Spring Boot 4 configures, the same one the portal reads snapshots with.
    private final ObjectMapper objectMapper;
    // Video review R2 (SPEC.md §2.1.5 / §3.2): every finance read and write needs VIEW_MONEY over the workspace (1615).
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;

    @Override
    /** AF A3 allowlist (Q-AF-7 = (b)): PDF hoá đơn là dữ liệu cần lấy về khi gói LOCKED — IgnoringLock. */
    public byte[] generateInvoicePDF(String callerUserId, GenerateInvoicePdfRequest request) {
        // msg#32-33 — verifyFinanceAccess(workspaceId), resolve về cùng WorkspaceAccessService (§0).
        workspaceAccessService.verifyAccessIgnoringLock(callerUserId, request.getWorkspaceId(), WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, request.getWorkspaceId());

        InvoicePdfData data = issued(request).orElseGet(() -> InvoicePdfData.builder()
                // OC F1 (BG6) D-OC-4: tra từ workspace đã qua guard ADMIN, không tin một trường tên trong payload.
                .issuerName(agencyBrandService.forWorkspace(request.getWorkspaceId()).agencyName())
                .invoiceNumber(request.getInvoiceNumber())
                .issueDate(request.getIssueDate())
                .dueDate(request.getDueDate())
                .subtotal(request.getSubtotal())
                .totalDue(request.getTotalDue())
                .currency(request.getCurrency())
                .billing(toBillingInfo(request.getBilling()))
                .items(toItems(request.getItems()))
                // Final review 2026-10-19: no editor sheet field from the payload — see GenerateInvoicePdfRequest.
                .build());

        // msg#36-37 — lỗi render (renderer đã tự bắt và ném PORTAL_INVOICE_PDF_RENDER_FAILED, cùng thất
        // bại mode với đường portal, tái dùng chứ không mint mã Finance-riêng).
        return invoicePdfRenderer.render(data);
    }

    @Override
    public byte[] renderPreview(InvoicePdfData previewData) {
        if (previewData == null || !previewData.preview()) {
            // Never a way to print an unstamped sheet from arbitrary data: only the editor's preview goes through here.
            throw new IllegalArgumentException("not a preview sheet");
        }
        return invoicePdfRenderer.render(previewData);
    }

    /** QA R3 VQ-07 — the stored invoice this number names in the caller's workspace, as its PDF prints it. */
    private Optional<InvoicePdfData> issued(GenerateInvoicePdfRequest request) {
        if (request.getInvoiceNumber() == null || request.getInvoiceNumber().isBlank()) {
            return Optional.empty();
        }
        return invoiceRepository.findByWorkspaceIdAndInvoiceNumber(request.getWorkspaceId(), request.getInvoiceNumber())
                .flatMap(invoice -> invoicePortalQuery.findById(invoice.getId()))
                .map(view -> IssuedInvoicePdf.of(view,
                        invoicePortalQuery.findItemsByInvoiceIdIn(List.of(view.id())), objectMapper));
    }

    private static PortalBillingInfo toBillingInfo(GenerateInvoicePdfRequest.BillingPayload b) {
        if (b == null) {
            return null;
        }
        return PortalBillingInfo.builder()
                .beneficiaryName(b.getBeneficiaryName())
                .bankName(b.getBankName())
                .accountNumber(b.getAccountNumber())
                .swiftCode(b.getSwiftCode())
                .address(b.getAddress())
                .currency(b.getCurrency())
                .build();
    }

    private static List<InvoicePdfItem> toItems(List<GenerateInvoicePdfRequest.ItemPayload> items) {
        if (items == null) {
            return List.of();
        }
        return items.stream()
                .map(it -> InvoicePdfItem.builder()
                        .description(it.getDescription())
                        .quantity(it.getQuantity())
                        .unitPrice(it.getUnitPrice())
                        .amount(it.getAmount())
                        .discountPercent(it.getDiscountPercent())
                        .groupLabel(it.getGroupLabel())
                        .build())
                .toList();
    }
}
