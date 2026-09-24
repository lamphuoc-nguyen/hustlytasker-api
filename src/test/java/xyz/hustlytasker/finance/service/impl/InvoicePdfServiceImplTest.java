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
 * §2), the payload -> {@link InvoicePdfData} mapping, and that this path never reads any {@code Invoice}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InvoicePdfServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private InvoicePdfRenderer invoicePdfRenderer;
    @Mock private xyz.hustlytasker.billing.service.AgencyBrandService agencyBrandService;

    private InvoicePdfServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new InvoicePdfServiceImpl(workspaceAccessService, invoicePdfRenderer, agencyBrandService);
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
}
