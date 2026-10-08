package xyz.hustlytasker.finance.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.finance.dto.request.GenerateInvoicePdfRequest;
import xyz.hustlytasker.finance.service.InvoicePdfService;
import xyz.hustlytasker.portal.pdf.InvoicePdfData;
import xyz.hustlytasker.portal.pdf.InvoicePdfItem;
import xyz.hustlytasker.portal.pdf.InvoicePdfRenderer;
import xyz.hustlytasker.portal.pdf.PortalBillingInfo;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.List;

/**
 * F14 msg#31-40 — tái sử dụng {@link InvoicePdfRenderer} (bean {@code OpenPdfInvoiceRenderer} của
 * {@code portal}, qua {@code NamedInterface("pdf")}) thay vì dựng một OpenPDF layout thứ hai. Payload đến
 * thẳng từ request (msg#31 "fetch POST pdfPayload"), không đọc {@code Invoice} nào — khác đường
 * {@code PortalInvoiceServiceImpl.loadForPdf}, vốn dựng {@link InvoicePdfData} từ một hoá đơn đã lưu.
 */
@Service
@RequiredArgsConstructor
public class InvoicePdfServiceImpl implements InvoicePdfService {

    private final WorkspaceAccessService workspaceAccessService;
    private final InvoicePdfRenderer invoicePdfRenderer;
    private final xyz.hustlytasker.billing.service.AgencyBrandService agencyBrandService;

    @Override
    /** AF A3 allowlist (Q-AF-7 = (b)): PDF hoá đơn là dữ liệu cần lấy về khi gói LOCKED — IgnoringLock. */
    public byte[] generateInvoicePDF(String callerUserId, GenerateInvoicePdfRequest request) {
        // msg#32-33 — verifyFinanceAccess(workspaceId), resolve về cùng WorkspaceAccessService (§0).
        workspaceAccessService.verifyAccessIgnoringLock(callerUserId, request.getWorkspaceId(), WorkspaceRole.ADMIN);

        InvoicePdfData data = InvoicePdfData.builder()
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
                .build();

        // msg#36-37 — lỗi render (renderer đã tự bắt và ném PORTAL_INVOICE_PDF_RENDER_FAILED, cùng thất
        // bại mode với đường portal, tái dùng chứ không mint mã Finance-riêng).
        return invoicePdfRenderer.render(data);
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
                        .build())
                .toList();
    }
}
