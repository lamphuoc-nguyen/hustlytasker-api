package xyz.hustlytasker.finance.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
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
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F14 Giai đoạn D — pure Mockito, no Docker. Covers {@link PaymentServiceImpl}'s cluster-4 branches
 * (checklist §3 cụm 4, msg#41-55): msg#43 workspace guard, msg#46 amount guard, msg#47-49 client scope,
 * msg#50/#52 — since OC B3 (Q-OC-3 = b, 2026-09-17) an {@code invoiceId} that does not resolve for (workspace, client)
 * is REJECTED with 404 before anything is saved (it used to be recorded verbatim while the invoice stayed unpaid).
 * QA R1 VQ-02 (2026-10-09): the invoice status is derived from the sum of its payments under the invoice advisory lock
 * (PAID iff sum >= totalDue, else SENT), a VOID invoice refuses payments, the status update is no longer swallowed, and
 * deletePayment recomputes too. Only the audit write (msg#53) stays best-effort on recordPayment.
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
                paymentRepository, invoiceRepository, auditLogService, clock, org.mockito.Mockito.mock(xyz.hustlytasker.task.scope.ViewScopeResolver.class));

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

    // msg#50 opt resolves + msg#52 — QA R1 VQ-02 replaced the old pin "invoice found -> status flips to PAID" (which held
    // for ANY amount): the payments now cover the total (sum 100 >= totalDue 100) -> PAID.
    @Test
    void recordPayment_paymentsCoverTotalDue_invoicePaid() {
        Invoice linked = invoice("inv-1", InvoiceStatus.SENT, BigDecimal.valueOf(100));
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1))
                .thenReturn(Optional.of(linked));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(100));

        PaymentResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID,
                baseRequest().invoiceId("inv-1").build());

        assertEquals("inv-1", response.getInvoiceId());
        ArgumentCaptor<Invoice> captor = ArgumentCaptor.forClass(Invoice.class);
        verify(invoiceRepository).save(captor.capture());
        assertEquals(InvoiceStatus.PAID, captor.getValue().getStatus());
    }

    // ---- QA R1 VQ-02: status derived from the sum of payments, under the invoice lock ------------------------------

    private Invoice invoice(String id, InvoiceStatus status, BigDecimal totalDue) {
        return Invoice.builder().id(id).workspaceId(WORKSPACE_ID).clientId(1).totalDue(totalDue).status(status).build();
    }

    private void givenPaymentsOnInvoiceSumTo(String invoiceId, BigDecimal sum) {
        when(paymentRepository.sumAmountByWorkspaceIdAndInvoiceId(WORKSPACE_ID, invoiceId)).thenReturn(sum);
    }

    @Test
    void recordPayment_isOneTransaction() throws NoSuchMethodException {
        assertTrue(PaymentServiceImpl.class.getMethod("recordPayment", String.class, String.class,
                RecordPaymentRequest.class).isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class));
        assertTrue(PaymentServiceImpl.class.getMethod("deletePayment", String.class, String.class, String.class)
                .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class));
    }

    @Test
    void recordPayment_partialPayment_invoiceStaysSent() {
        Invoice linked = invoice("inv-1", InvoiceStatus.SENT, BigDecimal.valueOf(1000));
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(linked));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(400));

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-1").amount(BigDecimal.valueOf(400)).build());

        assertEquals(InvoiceStatus.SENT, linked.getStatus(), "400 of 1000 collected is not paid");
        verify(paymentRepository).save(any(Payment.class));
        verify(invoiceRepository, never()).save(any());
    }

    // The lock is taken BEFORE the invoice state is read, the payment is flushed BEFORE the sum is taken.
    @Test
    void recordPayment_locksInvoiceBeforeReadingIt_andSumsAfterSavingThePayment() {
        Invoice linked = invoice("inv-1", InvoiceStatus.SENT, BigDecimal.valueOf(100));
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(linked));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(100));

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-1").build());

        InOrder order = inOrder(invoiceRepository, paymentRepository, auditLogService);
        order.verify(invoiceRepository).acquireAdvisoryLock("finance:invoice:inv-1");
        order.verify(invoiceRepository).findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1);
        order.verify(paymentRepository).save(any(Payment.class));
        order.verify(paymentRepository).flush();
        order.verify(paymentRepository).sumAmountByWorkspaceIdAndInvoiceId(WORKSPACE_ID, "inv-1");
        order.verify(invoiceRepository).save(linked);
        order.verify(auditLogService).record(WORKSPACE_ID, PROFILE_ID, ADMIN_ID, "finance.payment_recorded", "Payment", "payment-1");
    }

    @Test
    void recordPayment_overpayment_invoicePaid() {
        Invoice linked = invoice("inv-1", InvoiceStatus.SENT, BigDecimal.valueOf(100));
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(linked));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(150));

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-1").amount(BigDecimal.valueOf(150)).build());

        assertEquals(InvoiceStatus.PAID, linked.getStatus());
    }

    // Dead states DRAFT/OVERDUE behave like SENT: partial -> SENT, covered -> PAID.
    @Test
    void recordPayment_deadStatesBehaveLikeSent() {
        Invoice overdue = invoice("inv-1", InvoiceStatus.OVERDUE, BigDecimal.valueOf(100));
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(overdue));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(40));
        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-1").amount(BigDecimal.valueOf(40)).build());
        assertEquals(InvoiceStatus.SENT, overdue.getStatus());

        Invoice draft = invoice("inv-2", InvoiceStatus.DRAFT, BigDecimal.valueOf(100));
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-2", WORKSPACE_ID, 1)).thenReturn(Optional.of(draft));
        givenPaymentsOnInvoiceSumTo("inv-2", BigDecimal.valueOf(100));
        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-2").build());
        assertEquals(InvoiceStatus.PAID, draft.getStatus());
    }

    @Test
    void recordPayment_voidInvoice_refusedWithVoidCodeAndNothingSaved() {
        Invoice voided = invoice("inv-void", InvoiceStatus.VOID, BigDecimal.valueOf(100));
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-void", WORKSPACE_ID, 1)).thenReturn(Optional.of(voided));

        AppException ex = assertThrows(AppException.class, () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID,
                baseRequest().invoiceId("inv-void").build()));

        assertEquals(ErrorCode.FINANCE_INVOICE_VOID_NO_PAYMENT, ex.getErrorCode());
        assertEquals(InvoiceStatus.VOID, voided.getStatus());
        verify(invoiceRepository).acquireAdvisoryLock("finance:invoice:inv-void");
        verify(paymentRepository, never()).save(any());
        verify(invoiceRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    // ---- QA R1 VQ-02: deletePayment recomputes the invoice status --------------------------------------------------

    private Payment linkedPayment(String invoiceId) {
        return Payment.builder().id("p-1").clientId(1).workspaceId(WORKSPACE_ID).invoiceId(invoiceId)
                .amount(BigDecimal.valueOf(40)).paidAt(LocalDateTime.now()).build();
    }

    @Test
    void deletePayment_sumDropsBelowTotal_paidInvoiceBackToSent() {
        Payment payment = linkedPayment("inv-1");
        Invoice paid = invoice("inv-1", InvoiceStatus.PAID, BigDecimal.valueOf(100));
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(payment));
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID)).thenReturn(Optional.of(paid));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(60));

        service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1");

        assertEquals(InvoiceStatus.SENT, paid.getStatus());
        InOrder order = inOrder(paymentRepository, invoiceRepository, auditLogService);
        order.verify(paymentRepository).delete(payment);
        order.verify(paymentRepository).flush();
        order.verify(invoiceRepository).acquireAdvisoryLock("finance:invoice:inv-1");
        order.verify(invoiceRepository).findByIdAndWorkspaceId("inv-1", WORKSPACE_ID);
        order.verify(paymentRepository).sumAmountByWorkspaceIdAndInvoiceId(WORKSPACE_ID, "inv-1");
        order.verify(invoiceRepository).save(paid);
        order.verify(auditLogService).record(WORKSPACE_ID, PROFILE_ID, ADMIN_ID, "finance.payment_deleted", "Payment", "p-1");
    }

    @Test
    void deletePayment_remainingPaymentsStillCoverTotal_staysPaid() {
        Payment payment = linkedPayment("inv-1");
        Invoice paid = invoice("inv-1", InvoiceStatus.PAID, BigDecimal.valueOf(100));
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(payment));
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID)).thenReturn(Optional.of(paid));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(100));

        service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1");

        assertEquals(InvoiceStatus.PAID, paid.getStatus());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void deletePayment_voidInvoice_statusUntouched() {
        Payment payment = linkedPayment("inv-1");
        Invoice voided = invoice("inv-1", InvoiceStatus.VOID, BigDecimal.valueOf(100));
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(payment));
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID)).thenReturn(Optional.of(voided));

        service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1");

        assertEquals(InvoiceStatus.VOID, voided.getStatus());
        verify(paymentRepository).delete(payment);
        verify(paymentRepository, never()).sumAmountByWorkspaceIdAndInvoiceId(anyString(), anyString());
        verify(invoiceRepository, never()).save(any());
    }

    // ---- QA R1 review (2026-10-09): amount owed, zero-due rule, legacy rows ----------------------------------------

    private Invoice invoiceWithFigures(String id, InvoiceStatus status, String subtotal, String totalDue, String deducted) {
        return Invoice.builder().id(id).workspaceId(WORKSPACE_ID).clientId(1).status(status)
                .subtotalAmount(new BigDecimal(subtotal)).taxAmount(BigDecimal.ZERO).totalDue(new BigDecimal(totalDue))
                .clientDepositDeducted(new BigDecimal(deducted)).build();
    }

    // Issued before VQ-01: totalDue = subtotal (300) although 50 of deposit was taken. Paying the 250 actually owed is paid.
    @Test
    void recordPayment_preVq01DepositInvoice_payingTheNetAmountMarksPaid() {
        Invoice legacy = invoiceWithFigures("inv-1", InvoiceStatus.SENT, "300", "300", "50");
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(legacy));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(250));

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-1").amount(BigDecimal.valueOf(250)).build());

        assertEquals(InvoiceStatus.PAID, legacy.getStatus());
    }

    // Same legacy row marked PAID by the old rule: deleting a mistaken duplicate payment (500 -> 250 left) keeps it PAID.
    @Test
    void deletePayment_preVq01DepositInvoice_deletingADuplicateKeepsPaid() {
        Payment duplicate = linkedPayment("inv-1");
        Invoice legacy = invoiceWithFigures("inv-1", InvoiceStatus.PAID, "300", "300", "50");
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(duplicate));
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID)).thenReturn(Optional.of(legacy));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(250));

        service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1");

        assertEquals(InvoiceStatus.PAID, legacy.getStatus());
        verify(invoiceRepository, never()).save(any());
    }

    // Task prices carry more than 2 decimals; the UI pays in cents. 33.33 paid on 33.334 owed is paid.
    @Test
    void recordPayment_subCentTotal_paidAtTheCentAmount() {
        Invoice linked = invoiceWithFigures("inv-1", InvoiceStatus.SENT, "33.334", "33.334", "0");
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(linked));
        givenPaymentsOnInvoiceSumTo("inv-1", new BigDecimal("33.33"));

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-1").amount(new BigDecimal("33.33")).build());

        assertEquals(InvoiceStatus.PAID, linked.getStatus());
    }

    @Test
    void recordPayment_oneCentShort_staysSent() {
        Invoice linked = invoiceWithFigures("inv-1", InvoiceStatus.SENT, "33.335", "33.335", "0");
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(linked));
        givenPaymentsOnInvoiceSumTo("inv-1", new BigDecimal("33.33"));

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-1").amount(new BigDecimal("33.33")).build());

        assertEquals(InvoiceStatus.SENT, linked.getStatus(), "33.335 rounds to 33.34");
    }

    // Deposit covered the whole invoice ($0 due). Born SENT; a payment then its deletion must land on SENT again — the
    // status follows the figures, not the history (it used to stay PAID with no payment and could no longer be voided).
    @Test
    void deletePayment_zeroDueInvoice_lastPaymentGone_backToSentLikeAtCreation() {
        Payment payment = linkedPayment("inv-1");
        Invoice zeroDue = invoiceWithFigures("inv-1", InvoiceStatus.PAID, "120", "0", "120");
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(payment));
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID)).thenReturn(Optional.of(zeroDue));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.ZERO);

        service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1");

        assertEquals(InvoiceStatus.SENT, zeroDue.getStatus());
    }

    @Test
    void recordPayment_zeroDueInvoice_anyPaymentIsAnOverpayment_paid() {
        Invoice zeroDue = invoiceWithFigures("inv-1", InvoiceStatus.SENT, "120", "0", "120");
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(zeroDue));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.ONE);

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().invoiceId("inv-1").amount(BigDecimal.ONE).build());

        assertEquals(InvoiceStatus.PAID, zeroDue.getStatus());
    }

    // Legacy row left by the old VQ-02 bug: voided (tasks released, deposit refunded) then flipped to PAID by a payment.
    // It is void in fact: no new payment is taken, nothing saved.
    @Test
    void recordPayment_invoiceVoidedInFact_refusedWithVoidCodeAndNothingSaved() {
        Invoice flipped = invoiceWithFigures("inv-1", InvoiceStatus.PAID, "100", "60", "40");
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1)).thenReturn(Optional.of(flipped));
        when(invoiceRepository.tasksReleasedByEarlierVoid("inv-1")).thenReturn(true);

        AppException ex = assertThrows(AppException.class, () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID,
                baseRequest().invoiceId("inv-1").build()));

        assertEquals(ErrorCode.FINANCE_INVOICE_VOID_NO_PAYMENT, ex.getErrorCode());
        verify(paymentRepository, never()).save(any());
        verify(invoiceRepository, never()).save(any());
    }

    // ... and deleting its payment does NOT recompute it to SENT (which made it voidable — and refundable — again).
    @Test
    void deletePayment_invoiceVoidedInFact_statusNotRecomputed() {
        Payment payment = linkedPayment("inv-1");
        Invoice flipped = invoiceWithFigures("inv-1", InvoiceStatus.PAID, "100", "60", "40");
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(payment));
        when(invoiceRepository.findByIdAndWorkspaceId("inv-1", WORKSPACE_ID)).thenReturn(Optional.of(flipped));
        when(invoiceRepository.tasksReleasedByEarlierVoid("inv-1")).thenReturn(true);

        service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1");

        assertEquals(InvoiceStatus.PAID, flipped.getStatus());
        verify(paymentRepository).delete(payment);
        verify(paymentRepository, never()).sumAmountByWorkspaceIdAndInvoiceId(anyString(), anyString());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void deletePayment_noLinkedInvoice_neverTouchesInvoices() {
        Payment payment = linkedPayment(null);
        when(paymentRepository.findByIdAndWorkspaceId("p-1", WORKSPACE_ID)).thenReturn(Optional.of(payment));

        service.deletePayment(ADMIN_ID, WORKSPACE_ID, "p-1");

        verify(paymentRepository).delete(payment);
        verifyNoInteractions(invoiceRepository);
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

    // QA R1 VQ-02 replaced the old pin "msg#52 best-effort — a status-flip failure must NOT fail the call": payment and
    // invoice status are now one transaction, so the failure propagates (the transaction rolls the payment back) and no
    // "payment recorded" audit row is written for a payment that will not exist.
    @Test
    void recordPayment_invoiceStatusUpdateThrows_propagatesSoThePaymentRollsBack() {
        Invoice linked = invoice("inv-1", InvoiceStatus.SENT, BigDecimal.valueOf(100));
        when(invoiceRepository.findByIdAndWorkspaceIdAndClientId("inv-1", WORKSPACE_ID, 1))
                .thenReturn(Optional.of(linked));
        givenPaymentsOnInvoiceSumTo("inv-1", BigDecimal.valueOf(100));
        when(invoiceRepository.save(any(Invoice.class))).thenThrow(new RuntimeException("db blip"));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID,
                baseRequest().invoiceId("inv-1").build()));

        assertEquals("db blip", ex.getMessage());
        verifyNoInteractions(auditLogService);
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

    // ---- QA R3 VQ-03: Idempotency-Key ----------------------------------------------------------------------------------

    private static final String KEY = "rec-0b7c2f1e-6c1d-4d58-9a43-2f1b7d0e9c11";

    private Payment recorded(String invoiceId, String amount, String method, String note) {
        return Payment.builder().id("payment-first").clientId(1).workspaceId(WORKSPACE_ID).invoiceId(invoiceId)
                .amount(new BigDecimal(amount)).method(method).note(note).paidAt(LocalDateTime.now())
                .recordedById(ADMIN_ID).idempotencyKey(KEY).build();
    }

    @Test
    void vq03_aNewKey_isSavedOnThePaymentAndFlushedAtOnce() {
        when(paymentRepository.findByWorkspaceIdAndIdempotencyKey(WORKSPACE_ID, KEY)).thenReturn(Optional.empty());

        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().note("n").build(), "  " + KEY + " ");

        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        org.mockito.InOrder order = inOrder(paymentRepository, auditLogService);
        order.verify(paymentRepository).save(saved.capture());
        order.verify(paymentRepository).flush();
        order.verify(auditLogService).record(WORKSPACE_ID, PROFILE_ID, ADMIN_ID, "finance.payment_recorded", "Payment",
                "payment-1");
        assertEquals(KEY, saved.getValue().getIdempotencyKey(), "trimmed key stored");
    }

    @Test
    void vq03_theSameKeyAndPayload_returnsTheRecordedPayment_noSaveNoAuditNoInvoiceWork() {
        when(paymentRepository.findByWorkspaceIdAndIdempotencyKey(WORKSPACE_ID, KEY))
                .thenReturn(Optional.of(recorded("inv-1", "100.000000", "Bank", "n")));

        PaymentResponse response = service.recordPayment(ADMIN_ID, WORKSPACE_ID,
                baseRequest().invoiceId("inv-1").method("Bank").note("n").build(), KEY);

        assertEquals("payment-first", response.getId());
        verify(paymentRepository, never()).save(any());
        verifyNoInteractions(invoiceRepository, auditLogService, clientRepository, entitlementsService);
    }

    @Test
    void vq03_theSameKeyWithAnotherPayload_isRefusedWith1600_nothingSaved() {
        when(paymentRepository.findByWorkspaceIdAndIdempotencyKey(WORKSPACE_ID, KEY))
                .thenReturn(Optional.of(recorded(null, "100", null, "n")));

        for (RecordPaymentRequest other : List.of(
                baseRequest().note("n").amount(new BigDecimal("101")).build(),
                baseRequest().note("other").build(),
                baseRequest().note("n").invoiceId("inv-1").build(),
                baseRequest().note("n").method("Cash").build(),
                baseRequest().note("n").clientId(2).build())) {
            AppException ex = assertThrows(AppException.class,
                    () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, other, KEY));
            assertEquals(ErrorCode.FINANCE_PAYMENT_KEY_REUSED, ex.getErrorCode());
        }
        assertEquals(1600, ErrorCode.FINANCE_PAYMENT_KEY_REUSED.getCode());
        verify(paymentRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void vq03_noKeyOrABlankKey_behavesAsBefore_neverLooksUpAKey() {
        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().build());
        service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().build(), "   ");

        verify(paymentRepository, never()).findByWorkspaceIdAndIdempotencyKey(any(), any());
        verify(paymentRepository, times(2)).save(any(Payment.class));
        verify(paymentRepository, never()).flush();
    }

    @Test
    void vq03_aKeyLongerThan255Characters_isRefusedBeforeAnythingIsRead() {
        AppException ex = assertThrows(AppException.class,
                () -> service.recordPayment(ADMIN_ID, WORKSPACE_ID, baseRequest().build(), "k".repeat(256)));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        verifyNoInteractions(paymentRepository, clientRepository);
    }

    @Test
    void vq03_samePayload_comparesAmountsAsNumbers() {
        Payment p = recorded("inv-1", "40.000000000000000000000000000000", null, null);
        assertEquals(true, PaymentServiceImpl.samePayload(p,
                RecordPaymentRequest.builder().clientId(1).invoiceId("inv-1").amount(new BigDecimal("40")).build()));
        assertEquals(false, PaymentServiceImpl.samePayload(p,
                RecordPaymentRequest.builder().clientId(1).invoiceId("inv-1").amount(new BigDecimal("40.01")).build()));
    }
}
