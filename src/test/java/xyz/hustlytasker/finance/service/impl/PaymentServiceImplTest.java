package xyz.hustlytasker.finance.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.RecordPaymentRequest;
import xyz.hustlytasker.finance.dto.response.PaymentResponse;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.entity.Payment;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.repository.PaymentRepository;
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F14 Giai đoạn D — pure Mockito, no Docker. Covers {@link PaymentServiceImpl}'s cluster-4 branches
 * (checklist §3 cụm 4, msg#41-55): msg#43 workspace guard, msg#46 amount guard, msg#47-49 client scope,
 * msg#50/#52 — since OC B3 (Q-OC-3 = b, 2026-09-17) an {@code invoiceId} that does not resolve for (workspace, client)
 * is REJECTED with 404 before anything is saved (it used to be recorded verbatim while the invoice stayed unpaid) — and
 * the best-effort try/catch around both the status flip (msg#52) and the audit write (msg#53) is unchanged.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String PROFILE_ID = "profile-1";

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private FinanceProfileResolver financeProfileResolver;
    @Mock private ClientRepository clientRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private InvoiceRepository invoiceRepository;
    @Mock private AuditLogService auditLogService;
    // F17 F: recordPayment/deletePayment giờ đi qua khoá ghi theo gói — mock trả null = cho qua.
    @Mock private xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;

    private PaymentServiceImpl service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-09-01T10:00:00Z"), ZoneId.systemDefault());
        service = new PaymentServiceImpl(workspaceAccessService, financeProfileResolver, entitlementsService, clientRepository,
                paymentRepository, invoiceRepository, auditLogService, clock);

        when(financeProfileResolver.resolveProfileId(WORKSPACE_ID)).thenReturn(PROFILE_ID);
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            if (p.getId() == null) p.setId("payment-1");
            return p;
        });
        when(clientRepository.findByIdAndStatusAndProfileId(1, "ACTIVE", PROFILE_ID)).thenReturn(
                Optional.of(Client.builder().id(1).name("C").status("ACTIVE").profileId(PROFILE_ID).build()));
    }

    private RecordPaymentRequest.RecordPaymentRequestBuilder baseRequest() {
        return RecordPaymentRequest.builder().clientId(1).amount(BigDecimal.valueOf(100));
    }

    // ---- recordPayment ------------------------------------------------------------------------------

    @Test
    void recordPayment_notAdmin_throwsAndTouchesNothingElse() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        assertThrows(AppException.class, () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().build()));
        verifyNoInteractions(clientRepository, paymentRepository, invoiceRepository, auditLogService);
    }

    // msg#46 — service-level guard (defence in depth behind @DecimalMin at the DTO layer).
    @Test
    void recordPayment_zeroAmount_throwsInvalidPaymentAmount() {
        AppException ex = assertThrows(AppException.class, () -> service.recordPayment(
                ADMIN_ID, WORKSPACE_ID, baseRequest().amount(BigDecimal.ZERO).build()));
        assertEquals(ErrorCode.FINANCE_INVALID_PAYMENT_AMOUNT, ex.getErrorCode());
        verifyNoInteractions(clientRepository, paymentRepository);
    }

    @Test
    void recordPayment_negativeAmount_throwsInvalidPaymentAmount() {
        AppException ex = assertThrows(AppException.class, () -> service.recordPayment(
                ADMIN_ID, WORKSPACE_ID, baseRequest().amount(BigDecimal.valueOf(-5)).build()));
        assertEquals(ErrorCode.FINANCE_INVALID_PAYMENT_AMOUNT, ex.getErrorCode());
    }

    @Test
    void recordPayment_nullAmount_throwsInvalidPaymentAmount() {
        AppException ex = assertThrows(AppException.class, () -> service.recordPayment(
                ADMIN_ID, WORKSPACE_ID, baseRequest().amount(null).build()));
        assertEquals(ErrorCode.FINANCE_INVALID_PAYMENT_AMOUNT, ex.getErrorCode());
    }

    // msg#48-49 — client not found under this profile/workspace.
    @Test
    void recordPayment_clientNotFound_throws() {
        when(clientRepository.findByIdAndStatusAndProfileId(1, "ACTIVE", PROFILE_ID)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().build()));
        assertEquals(ErrorCode.FINANCE_CLIENT_NOT_FOUND, ex.getErrorCode());
        verifyNoInteractions(paymentRepository, invoiceRepository);
    }

    // No invoiceId supplied — invoice lookup is never even attempted, payment saved with a null invoiceId.
    @Test
    void recordPayment_noInvoiceId_savesWithNullInvoiceIdAndNeverTouchesInvoiceRepository() {
        PaymentResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().build());

        assertNull(response.getInvoiceId());
        verifyNoInteractions(invoiceRepository);
        verify(auditLogService).record(WORKSPACE_ID, PROFILE_ID, ADMIN_ID, "finance.payment_recorded", "Payment", "payment-1");
    }

    // msg#50 opt resolves + msg#52 opt resolves — invoice found -> status flips to PAID.
    @Test
    void recordPayment_invoiceLinkResolves_flipsInvoiceStatusToPaid() {
        Invoice linked = Invoice.builder().id("inv-1").status(InvoiceStatus.SENT).build();
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1))
                .thenReturn(Optional.of(linked));

        PaymentResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID,
                baseRequest().invoiceId("inv-1").build());

        assertEquals("inv-1", response.getInvoiceId());
        ArgumentCaptor<Invoice> captor = ArgumentCaptor.forClass(Invoice.class);
        verify(invoiceRepository).save(captor.capture());
        assertEquals(InvoiceStatus.PAID, captor.getValue().getStatus());
    }

    // OC B3 (OPEN_ITEMS N47-7, Q-OC-3 = b, 2026-09-17) — replaces the F14 C pin "invoiceId written verbatim even
    // when the link lookup fails". That wrote another workspace's (or a garbage) invoice id into the ledger and told
    // the admin "success" while the invoice was never marked PAID. Now: 404 FINANCE_INVOICE_NOT_FOUND, nothing saved.
    @Test
    void recordPayment_invoiceLinkDoesNotResolve_isRejectedAndNothingIsSaved() {
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-ghost", WORKSPACE_ID, 1))
                .thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class, () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID,
                baseRequest().invoiceId("inv-ghost").build()));

        assertEquals(ErrorCode.FINANCE_INVOICE_NOT_FOUND, ex.getErrorCode());
        verify(paymentRepository, never()).save(any());
        verify(invoiceRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    // msg#52 best-effort — a failure flipping invoice status must NOT roll back the payment already saved.
    @Test
    void recordPayment_invoiceStatusFlipThrows_paymentStillSucceeds() {
        Invoice linked = Invoice.builder().id("inv-1").status(InvoiceStatus.SENT).build();
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1))
                .thenReturn(Optional.of(linked));
        when(invoiceRepository.save(any(Invoice.class))).thenThrow(new RuntimeException("db blip"));

        PaymentResponse response = assertDoesNotThrow(() -> service.recordPayment(ADMIN_ID, WORKSPACE_ID,
                baseRequest().invoiceId("inv-1").build()));

        assertNotNull(response.getId());
        verify(auditLogService).record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    // msg#53 best-effort — an audit write failure must NOT roll back or fail the whole call.
    @Test
    void recordPayment_auditWriteThrows_stillReturnsSuccessResponse() {
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        PaymentResponse response = assertDoesNotThrow(
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().build()));
        assertNotNull(response.getId());
    }

    // ---- deletePayment --------------------------------------------------------------------------------

    @Test
    void deletePayment_notFound_throws() {
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1"));
        assertEquals(ErrorCode.FINANCE_PAYMENT_NOT_FOUND, ex.getErrorCode());
        verify(paymentRepository, never()).delete(any());
    }

    @Test
    void deletePayment_happyPath_deletesAndAudits() {
        Payment payment = Payment.builder().id("p-1").clientId(1).workspaceId(WORKSPACE_ID)
                .amount(BigDecimal.TEN).paidAt(LocalDateTime.now()).build();
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(payment));

        service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1");

        verify(paymentRepository).delete(payment);
        verify(auditLogService).record(WORKSPACE_ID, PROFILE_ID, ADMIN_ID, "finance.payment_deleted", "Payment", "p-1");
    }

    // OC D4 (OPEN_ITEMS N19, Q-OC-15 = b): audit của xoá cứng là TRẦN — method nay @Transactional, lỗi audit ném ra ngoài
    // để rollback lệnh xoá (chứng minh rollback thật ở FinanceHardDeleteAuditIntegrationTest; ở đây chỉ ghim "không nuốt").
    // Trước D4 test này tên `…_deleteStillHappened` và assertDoesNotThrow.
    @Test
    void deletePayment_auditWriteThrows_propagatesSoTheTransactionRollsBack() {
        Payment payment = Payment.builder().id("p-1").clientId(1).workspaceId(WORKSPACE_ID)
                .amount(BigDecimal.TEN).paidAt(LocalDateTime.now()).build();
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(payment));
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        RuntimeException ex = assertThrows(RuntimeException.class, () -> service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1"));
        assertEquals("audit down", ex.getMessage());
    }

    // ---- getClientPayments ----------------------------------------------------------------------------

    @Test
    void getClientPayments_notAdmin_throwsBeforeQuerying() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        assertThrows(AppException.class, () -> service.getClientPayments(ADMIN_ID, WORKSPACE_ID, 1));
        verifyNoInteractions(paymentRepository);
    }
}
