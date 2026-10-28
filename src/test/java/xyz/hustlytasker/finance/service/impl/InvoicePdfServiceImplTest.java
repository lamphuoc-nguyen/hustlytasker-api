package xyz.hustlytasker.finance.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.GenerateInvoicePdfRequest;
import xyz.hustlytasker.portal.pdf.InvoicePdfData;
import xyz.hustlytasker.portal.pdf.InvoicePdfRenderer;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F14 Giai đoạn D — pure Mockito. Covers checklist §3 cụm 3 (msg#31-40): msg#32-33 workspace guard using
 * {@code request.getWorkspaceId()} (the ONLY finance endpoint that takes it from the body, not the path —
 * §2) and the payload -> {@link InvoicePdfData} mapping. QA R3 VQ-07: when the invoice number names a stored invoice of
 * the workspace, the PDF is built from that stored row instead (status VOID, issuer frozen in its snapshot).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InvoicePdfServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private InvoicePdfRenderer invoicePdfRenderer;
    @Mock private xyz.hustlytasker.billing.service.AgencyBrandService agencyBrandService;
    // QA R3 VQ-07: a number that names a stored invoice of the workspace is rendered from that invoice.
    @Mock private xyz.hustlytasker.finance.repository.InvoiceRepository invoiceRepository;
    @Mock private xyz.hustlytasker.portal.invoice.InvoicePortalQuery invoicePortalQuery;

    private InvoicePdfServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new InvoicePdfServiceImpl(workspaceAccessService, invoicePdfRenderer, agencyBrandService,
                invoiceRepository, invoicePortalQuery, new tools.jackson.databind.ObjectMapper(), org.mockito.Mockito.mock(xyz.hustlytasker.task.scope.ViewScopeResolver.class));
        when(agencyBrandService.forWorkspace(WORKSPACE_ID)).thenReturn(
                new xyz.hustlytasker.billing.service.AgencyBrand("Blue Fox Studio", null, null, true, true));
    }

    private GenerateInvoicePdfRequest.GenerateInvoicePdfRequestBuilder baseRequest() {
        return GenerateInvoicePdfRequest.builder().workspaceId(WORKSPACE_ID).invoiceNumber("INV-2026-0001")
                .totalDue(BigDecimal.valueOf(500));
    }

    @Test
    void generateInvoicePDF_notAdmin_throwsAndNeverRenders() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                // AF A3 allowlist (Q-AF-7 = (b)): PDF hoá đơn là đường lấy dữ liệu về khi LOCKED — guard đổi sang IgnoringLock.
                .when(workspaceAccessService).verifyAccessIgnoringLock(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        assertThrows(AppException.class, () -> service.generateInvoicePDF(ADMIN_ID, baseRequest().build()));
        verifyNoInteractions(invoicePdfRenderer);
    }

    @Test
    void generateInvoicePDF_happyPath_mapsPayloadAndReturnsRendererBytes() {
        byte[] pdfBytes = {1, 2, 3};
        when(invoicePdfRenderer.render(any(InvoicePdfData.class))).thenReturn(pdfBytes);

        GenerateInvoicePdfRequest.BillingPayload billing = GenerateInvoicePdfRequest.BillingPayload.builder()
                .beneficiaryName("ABC").bankName("VCB").accountNumber("123").swiftCode("SW").address("Addr")
                .currency("USD").build();
        GenerateInvoicePdfRequest.ItemPayload item = GenerateInvoicePdfRequest.ItemPayload.builder()
                .description("Task A").quantity(1).unitPrice(BigDecimal.TEN).amount(BigDecimal.TEN).build();
        GenerateInvoicePdfRequest request = baseRequest().billing(billing).items(List.of(item)).build();

        byte[] result = service.generateInvoicePDF(ADMIN_ID, request);

        assertArrayEquals(pdfBytes, result);
        ArgumentCaptor<InvoicePdfData> captor = ArgumentCaptor.forClass(InvoicePdfData.class);
        verify(invoicePdfRenderer).render(captor.capture());
        InvoicePdfData data = captor.getValue();
        assertEquals("INV-2026-0001", data.invoiceNumber());
        assertEquals(1, data.items().size());
        assertEquals("ABC", data.billing().beneficiaryName());
    }

    @Test
    void generateInvoicePDF_nullBillingAndItems_mapsToNullBillingAndEmptyItems() {
        when(invoicePdfRenderer.render(any(InvoicePdfData.class))).thenReturn(new byte[0]);

        service.generateInvoicePDF(ADMIN_ID, baseRequest().build());

        ArgumentCaptor<InvoicePdfData> captor = ArgumentCaptor.forClass(InvoicePdfData.class);
        verify(invoicePdfRenderer).render(captor.capture());
        assertNull(captor.getValue().billing());
        assertTrue(captor.getValue().items().isEmpty());
    }

    @Test
    void generateInvoicePDF_rendererThrows_propagates() {
        when(invoicePdfRenderer.render(any())).thenThrow(new AppException(ErrorCode.INTERNAL_SERVER_ERROR));

        assertThrows(AppException.class, () -> service.generateInvoicePDF(ADMIN_ID, baseRequest().build()));
    }

    /** OC F1 (BG6) D-OC-4: tên đầu tờ là agency của workspace request (đã qua guard), không phải một trường payload. */
    @Test
    void generateInvoicePDF_headsThePdfWithTheWorkspacesAgency() {
        when(invoicePdfRenderer.render(any(InvoicePdfData.class))).thenReturn(new byte[]{1});

        service.generateInvoicePDF(ADMIN_ID, baseRequest().build());

        org.mockito.ArgumentCaptor<InvoicePdfData> data = org.mockito.ArgumentCaptor.forClass(InvoicePdfData.class);
        verify(invoicePdfRenderer).render(data.capture());
        assertEquals("Blue Fox Studio", data.getValue().issuerName());
    }

    // ---- QA R3 VQ-07 ---------------------------------------------------------------------------------------------------

    private void givenStoredInvoice(String status) {
        xyz.hustlytasker.finance.entity.Invoice stored = xyz.hustlytasker.finance.entity.Invoice.builder()
                .id("inv-1").invoiceNumber("INV-2026-0001").workspaceId(WORKSPACE_ID).build();
        when(invoiceRepository.findByWorkspaceIdAndInvoiceNumber(WORKSPACE_ID, "INV-2026-0001"))
                .thenReturn(java.util.Optional.of(stored));
        when(invoicePortalQuery.findById("inv-1")).thenReturn(java.util.Optional.of(
                new xyz.hustlytasker.portal.invoice.InvoicePortalQuery.InvoiceView("inv-1", "INV-2026-0001", 7,
                        WORKSPACE_ID, null, null, new BigDecimal("300"), new BigDecimal("250"), status, null,
                        "{\"issuerName\":\"Old Fox Studio\",\"beneficiaryName\":\"NGUYEN VAN A\","
                                + "\"accountNumber\":\"0011\",\"currency\":\"USD\",\"notes\":\"internal\"}")));
        when(invoicePortalQuery.findItemsByInvoiceIdIn(List.of("inv-1"))).thenReturn(List.of(
                new xyz.hustlytasker.portal.invoice.InvoicePortalQuery.InvoiceItemView("inv-1", "Edit", 1,
                        new BigDecimal("300"), new BigDecimal("300"))));
        when(invoicePdfRenderer.render(any(InvoicePdfData.class))).thenReturn(new byte[]{1});
    }

    private InvoicePdfData rendered() {
        ArgumentCaptor<InvoicePdfData> captor = ArgumentCaptor.forClass(InvoicePdfData.class);
        verify(invoicePdfRenderer).render(captor.capture());
        return captor.getValue();
    }

    @Test
    void vq07_aStoredVoidInvoice_isRenderedFromTheStoredRow_voided_issuerFromTheSnapshot() {
        givenStoredInvoice("VOID");

        // The web app sends the figures it holds, never a status.
        service.generateInvoicePDF(ADMIN_ID, baseRequest().subtotal(new BigDecimal("999")).currency("EUR").build());

        InvoicePdfData data = rendered();
        assertTrue(data.voided());
        assertEquals("Old Fox Studio", data.issuerName(), "the issuer frozen at issue, not the live agency");
        assertEquals(0, new BigDecimal("300").compareTo(data.subtotal()), "stored figures, payload ignored");
        assertEquals(0, new BigDecimal("250").compareTo(data.totalDue()));
        assertEquals("USD", data.currency());
        assertEquals("NGUYEN VAN A", data.billing().beneficiaryName());
        assertEquals(1, data.items().size());
        verify(agencyBrandService, never()).forWorkspace(anyString());
    }

    @Test
    void vq07_aStoredSentInvoice_isNotVoided() {
        givenStoredInvoice("SENT");

        service.generateInvoicePDF(ADMIN_ID, baseRequest().build());

        assertFalse(rendered().voided());
    }

    @Test
    void vq07_aNumberOfNoStoredInvoice_rendersThePayloadAsBefore() {
        when(invoiceRepository.findByWorkspaceIdAndInvoiceNumber(WORKSPACE_ID, "INV-2026-0001"))
                .thenReturn(java.util.Optional.empty());
        when(invoicePdfRenderer.render(any(InvoicePdfData.class))).thenReturn(new byte[]{1});

        service.generateInvoicePDF(ADMIN_ID, baseRequest().build());

        InvoicePdfData data = rendered();
        assertFalse(data.voided());
        assertEquals("Blue Fox Studio", data.issuerName());
        assertEquals(0, new BigDecimal("500").compareTo(data.totalDue()));
        verifyNoInteractions(invoicePortalQuery);
    }
}
