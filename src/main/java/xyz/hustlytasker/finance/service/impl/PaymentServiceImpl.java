package xyz.hustlytasker.finance.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;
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
import xyz.hustlytasker.finance.service.PaymentService;
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * F14 Giai đoạn C — cụm 4 (msg#41-55): ghi, xoá và liệt kê khoản thu của khách.
 *
 * <p><b>QA R1 VQ-02 (2026-10-09) — trạng thái hoá đơn suy từ tổng các khoản thu.</b> Thay thiết kế cũ "hai bước độc lập,
 * không transaction" (lưu payment rồi đánh PAID vô điều kiện, nuốt lỗi), vốn biến một khoản thu $1 cho hoá đơn $1.000
 * thành PAID và nhận cả khoản thu vào hoá đơn VOID:
 * <ul>
 *   <li>{@link #recordPayment} và {@link #deletePayment} mỗi method là MỘT transaction;</li>
 *   <li>khi có hoá đơn liên quan, lấy CÙNG advisory lock {@code "finance:invoice:" + invoiceId} mà
 *       {@code InvoiceServiceImpl.voidInvoice} dùng, TRƯỚC khi đọc trạng thái hoá đơn — ghi thu, xoá thu và huỷ hoá đơn
 *       trên cùng một hoá đơn chạy tuần tự;</li>
 *   <li>hoá đơn VOID không nhận khoản thu ({@code FINANCE_INVOICE_VOID_NO_PAYMENT}, không lưu gì) — kể cả hàng cũ mà lỗi
 *       VQ-02 đã lật VOID → PAID (task đã bị void nhả ra, xem {@code InvoiceRepository.tasksReleasedByEarlierVoid}); xoá thu
 *       trên những hàng đó không tính lại trạng thái;</li>
 *   <li>sau khi ghi/xoá: {@code PAID} khi và chỉ khi tổng khoản thu ≥ số khách thật sự nợ
 *       ({@code InvoiceServiceImpl.amountOwed}: {@code totalDue}, hoặc phần sau cọc với hoá đơn tạo trước VQ-01, làm tròn
 *       cent) VÀ có gì đó để trả hoặc đã trả ({@code owed > 0 || paid > 0}), ngược lại {@code SENT}. Trả thừa vẫn PAID;
 *       DRAFT/OVERDUE — trạng thái chết — xử như SENT. Hoá đơn cọc trả hết ($0) không khoản thu nào là SENT, đúng như lúc
 *       tạo — trạng thái chỉ phụ thuộc số liệu hiện tại, không phụ thuộc lịch sử ghi/xoá. Lỗi cập nhật hoá đơn không còn bị
 *       nuốt.</li>
 * </ul>
 * Dòng audit {@code finance.payment_recorded} vẫn best-effort ({@code AuditLogService.record} là {@code REQUIRES_NEW});
 * {@code finance.payment_deleted} vẫn TRẦN (OC D4).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

    /** Cùng tiền tố {@code InvoiceServiceImpl.ADVISORY_LOCK_PREFIX} — PHẢI trùng để ghi thu và void loại trừ nhau. */
    private static final String INVOICE_LOCK_PREFIX = "finance:invoice:";

    private final WorkspaceAccessService workspaceAccessService;
    private final FinanceProfileResolver financeProfileResolver;
    // F17 F: ghi/xoá Payment là đường ghi lên sổ tiền — bảng rule × path hàng "ghi Payment".
    private final xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final PaymentRepository paymentRepository;
    private final InvoiceRepository invoiceRepository;
    private final AuditLogService auditLogService;
    private final Clock clock;
    // Video review R2 (SPEC.md §2.1.5 / §3.2): every finance read and write needs VIEW_MONEY over the workspace (1615).
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;

    @Override
    @Transactional
    public PaymentResponse recordPayment(String callerUserId, String workspaceId, RecordPaymentRequest request) {
        return recordPayment(callerUserId, workspaceId, request, null);
    }

    /**
     * QA R3 VQ-03 (2026-10-09) — one Record payment submission is ONE payment. {@code idempotencyKey} is the
     * {@code Idempotency-Key} header (null/blank = none: every call is a payment, as before — old clients keep working).
     * <ul>
     *   <li>a payment with this key in this workspace exists ⇒ same payload ({@link #samePayload}) returns it as it is: no
     *       second row, no audit line, no status recompute, no other check (a retry after the invoice became PAID still gets
     *       its answer); another payload ⇒ {@code FINANCE_PAYMENT_KEY_REUSED}, nothing saved. Looked up right after the
     *       access check and before anything else is read or locked;</li>
     *   <li>otherwise the payment is recorded exactly as before, carrying the key, and FLUSHED at once: when a twin with the
     *       same key won the race, V79's unique index fails this insert HERE — before the status recompute and the audit
     *       line — and the whole transaction rolls back (nothing of the loser is kept). The caller then calls again and the
     *       lookup above answers with the committed winner ({@code FinancePaymentController}). Never de-duplicated by
     *       amount, note or date.</li>
     * </ul>
     */
    @Override
    @Transactional
    public PaymentResponse recordPayment(String callerUserId, String workspaceId, RecordPaymentRequest request,
                                         String idempotencyKey) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);

        // msg#46 — bean validation (@DecimalMin) đã chặn ở tầng request; giữ lại kiểm ở service cho path
        // gọi trực tiếp không qua controller (test, call site khác) — cùng nguyên tắc F12 B-2.
        if (request.getAmount() == null || request.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new AppException(ErrorCode.FINANCE_INVALID_PAYMENT_AMOUNT);
        }

        String key = normalizeKey(idempotencyKey);
        if (key != null) {
            java.util.Optional<Payment> recorded = paymentRepository.findByWorkspaceIdAndIdempotencyKey(workspaceId, key);
            if (recorded.isPresent()) {
                if (!samePayload(recorded.get(), request)) {
                    throw new AppException(ErrorCode.FINANCE_PAYMENT_KEY_REUSED);
                }
                log.info("finance.payment.replayed paymentId={} workspaceId={}", recorded.get().getId(), workspaceId);
                return toResponse(recorded.get());
            }
        }

        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        // F17 F: khoá ghi theo gói.
        entitlementsService.assertWriteAllowed(profileId);
        Client client = clientRepository.findByIdAndStatusAndProfileId(request.getClientId(), "ACTIVE", profileId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_CLIENT_NOT_FOUND));

        // msg#50 opt. OC B3 (OPEN_ITEMS N47-7, Q-OC-3 = b, 2026-09-17): invoiceId gửi lên mà không thuộc (workspace, client)
        // ⇒ 404 FINANCE_INVOICE_NOT_FOUND TRƯỚC khi lưu Payment. QA R1 VQ-02: khoá hoá đơn TRƯỚC khi đọc trạng thái — chưa
        // có gì của hoá đơn này nằm trong persistence context của transaction, nên lượt đọc dưới khoá là đọc mới.
        Invoice linkedInvoice = null;
        if (request.getInvoiceId() != null) {
            invoiceRepository.acquireAdvisoryLock(INVOICE_LOCK_PREFIX + request.getInvoiceId());
            linkedInvoice = invoiceRepository.findByIdAndWorkspaceIdAndClientId(
                            request.getInvoiceId(), workspaceId, request.getClientId())
                    .orElseThrow(() -> new AppException(ErrorCode.FINANCE_INVOICE_NOT_FOUND));
            if (linkedInvoice.getStatus() == InvoiceStatus.VOID || isVoidedInFact(linkedInvoice)) {
                throw new AppException(ErrorCode.FINANCE_INVOICE_VOID_NO_PAYMENT);
            }
        }

        Payment payment = Payment.builder()
                .clientId(client.getId())
                .workspaceId(workspaceId)
                .profileId(profileId)
                .invoiceId(linkedInvoice == null ? null : linkedInvoice.getId())
                .amount(request.getAmount())
                .paidAt(LocalDateTime.now(clock))
                .method(request.getMethod())
                .note(request.getNote())
                .recordedById(callerUserId)
                .idempotencyKey(key)
                .build();
        payment = paymentRepository.save(payment);
        if (key != null) {
            // QA R3 VQ-03: a lost race on the key fails HERE, before anything else of this submission is written.
            paymentRepository.flush();
        }

        if (linkedInvoice != null) {
            recomputeInvoiceStatus(linkedInvoice, workspaceId);
        }

        // msg#53 — best-effort: hàng Payment tự là vết của thao tác này (luật P7 F1 vế (a) ⇒ BỌC).
        try {
            auditLogService.record(workspaceId, profileId, callerUserId,
                    "finance.payment_recorded", "Payment", payment.getId());
        } catch (RuntimeException e) {
            log.warn("finance.payment.audit_write_failed paymentId={}", payment.getId(), e);
        }

        return toResponse(payment);
    }

    /**
     * OC D4 (OPEN_ITEMS N19, Q-OC-15 = b) — xoá cứng không để lại vết nào ngoài dòng audit, nên xoá và audit phải cùng sống
     * cùng chết. {@code AuditLogService.record} là {@code REQUIRES_NEW} (commit riêng), vì thế: audit ném ⇒ transaction này
     * rollback ⇒ hàng Payment còn nguyên (luật P7 F1, giao điểm (a)+(b) ⇒ TRẦN). {@code flush()} trước audit để lỗi của chính
     * lệnh xoá nổ TRƯỚC khi dòng audit kịp commit, không thì audit kể một vụ xoá chưa xảy ra.
     *
     * <p>QA R1 VQ-02: khoản thu gắn hoá đơn chưa VOID ⇒ khoá hoá đơn rồi tính lại trạng thái từ tổng các khoản thu còn lại
     * (PAID → SENT khi tổng tụt dưới {@code totalDue}) — trước audit, để lỗi ở bước này cũng rollback lệnh xoá.
     */
    @Override
    @Transactional
    public void deletePayment(String callerUserId, String workspaceId, String paymentId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        // F17 F: khoá ghi theo gói.
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        entitlementsService.assertWriteAllowed(profileId);
        Payment payment = paymentRepository.findByIdAndWorkspaceId(paymentId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_PAYMENT_NOT_FOUND));
        String invoiceId = payment.getInvoiceId();
        paymentRepository.delete(payment);
        paymentRepository.flush();

        if (invoiceId != null) {
            invoiceRepository.acquireAdvisoryLock(INVOICE_LOCK_PREFIX + invoiceId);
            invoiceRepository.findByIdAndWorkspaceId(invoiceId, workspaceId)
                    .filter(invoice -> invoice.getStatus() != InvoiceStatus.VOID && !isVoidedInFact(invoice))
                    .ifPresent(invoice -> recomputeInvoiceStatus(invoice, workspaceId));
        }

        // P7 F1 — TRẦN từ OC D4 (trước đó BỌC chỉ vì vế (b): method không có @Transactional nên ném cũng không rollback
        // được gì). P7 D11: profileId resolve ở trên, cùng transaction.
        auditLogService.record(workspaceId, profileId,
                callerUserId, "finance.payment_deleted", "Payment", paymentId);
    }

    @Override
    public List<PaymentResponse> getClientPayments(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        return paymentRepository.findByWorkspaceIdAndClientId(workspaceId, clientId).stream()
                .map(PaymentServiceImpl::toResponse)
                .toList();
    }

    /**
     * QA R1 review (2026-10-09) — hàng cũ mà lỗi VQ-02 để lại: hoá đơn đã void (task đã nhả, cọc đã hoàn) rồi bị một khoản
     * thu lật về PAID. Coi như VOID: không nhận thu, không tính lại trạng thái — nếu tính lại, xoá khoản thu đưa nó về SENT và
     * {@code voidInvoice} sẽ chạy lần hai. Chủ sản phẩm quyết việc trả các hàng này về VOID (truy vấn đọc-only trong báo cáo
     * sửa lỗi).
     */
    private boolean isVoidedInFact(Invoice invoice) {
        return invoiceRepository.tasksReleasedByEarlierVoid(invoice.getId());
    }

    /**
     * QA R1 VQ-02, chốt lại sau review (2026-10-09) — luật DUY NHẤT cho trạng thái của một hoá đơn chưa VOID:
     * {@code PAID} khi và chỉ khi tổng mọi khoản thu gắn với nó ≥ {@link InvoiceServiceImpl#amountOwed} VÀ
     * {@code (owed > 0 || paid > 0)}, ngược lại {@code SENT}. Vế thứ hai giữ hoá đơn cọc trả hết ($0) không khoản thu nào ở
     * SENT như lúc tạo (vẫn void được để hoàn cọc), thay vì PAID sau một lượt ghi rồi xoá thu. Caller PHẢI đang giữ advisory
     * lock của hoá đơn và đã loại VOID. {@code flush()} trước câu tổng để khoản thu vừa ghi/xoá trong transaction này được tính.
     */
    private void recomputeInvoiceStatus(Invoice invoice, String workspaceId) {
        paymentRepository.flush();
        BigDecimal sum = paymentRepository.sumAmountByWorkspaceIdAndInvoiceId(workspaceId, invoice.getId());
        BigDecimal paid = sum == null ? BigDecimal.ZERO : sum;
        BigDecimal owed = InvoiceServiceImpl.amountOwed(invoice);
        boolean settled = paid.compareTo(owed) >= 0 && (owed.signum() > 0 || paid.signum() > 0);
        InvoiceStatus next = settled ? InvoiceStatus.PAID : InvoiceStatus.SENT;
        if (invoice.getStatus() != next) {
            invoice.setStatus(next);
            invoiceRepository.save(invoice);
        }
    }

    /** Longest {@code Idempotency-Key} accepted — a UUID is 36 characters; anything longer than this is not a key. */
    static final int MAX_KEY_LENGTH = 255;

    /** QA R3 VQ-03 — null/blank ⇒ no key; otherwise trimmed, at most {@link #MAX_KEY_LENGTH} characters. */
    static String normalizeKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String key = idempotencyKey.trim();
        if (key.length() > MAX_KEY_LENGTH) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Idempotency-Key tối đa " + MAX_KEY_LENGTH + " ký tự");
        }
        return key;
    }

    /**
     * QA R3 VQ-03 — "the same submission": every field of the request the payment was recorded from — client, amount (as a
     * number: 40 = 40.00), invoice, method, note. The date is the server's, so it is not part of it.
     */
    static boolean samePayload(Payment recorded, RecordPaymentRequest request) {
        return java.util.Objects.equals(recorded.getClientId(), request.getClientId())
                && recorded.getAmount() != null && request.getAmount() != null
                && recorded.getAmount().compareTo(request.getAmount()) == 0
                && java.util.Objects.equals(recorded.getInvoiceId(), request.getInvoiceId())
                && java.util.Objects.equals(recorded.getMethod(), request.getMethod())
                && java.util.Objects.equals(recorded.getNote(), request.getNote());
    }

    private static PaymentResponse toResponse(Payment p) {
        return PaymentResponse.builder()
                .id(p.getId())
                .clientId(p.getClientId())
                .workspaceId(p.getWorkspaceId())
                .invoiceId(p.getInvoiceId())
                .amount(p.getAmount())
                .paidAt(p.getPaidAt())
                .method(p.getMethod())
                .note(p.getNote())
                .recordedById(p.getRecordedById())
                .build();
    }
}
