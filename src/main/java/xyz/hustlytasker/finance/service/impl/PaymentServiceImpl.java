package xyz.hustlytasker.finance.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
 * F14 Giai đoạn C — cụm 4 (msg#41-55). {@link #recordPayment} cố ý KHÔNG bọc trong một
 * {@code @Transactional} bao trùm: {@code SimpleJpaRepository.save} tự mở transaction riêng cho từng lệnh
 * gọi, nên {@code payment.create} (msg#51, unconditional) commit độc lập với nhánh
 * {@code invoice.update(status PAID)} (msg#52, best-effort) — đúng ngữ nghĩa "hai opt độc lập, không lồng
 * nhau" mà checklist §3 cụm 4 nhấn mạnh: một lỗi ở bước cập nhật invoice hoặc ghi audit KHÔNG được kéo
 * theo rollback khoản thanh toán đã ghi.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

    private final WorkspaceAccessService workspaceAccessService;
    private final FinanceProfileResolver financeProfileResolver;
    // F17 F: ghi/xoá Payment là đường ghi lên sổ tiền — bảng rule × path hàng "ghi Payment".
    private final xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final PaymentRepository paymentRepository;
    private final InvoiceRepository invoiceRepository;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Override
    public PaymentResponse recordPayment(String callerUserId, String workspaceId, RecordPaymentRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        // msg#46 — bean validation (@DecimalMin) đã chặn ở tầng request; giữ lại kiểm ở service cho path
        // gọi trực tiếp không qua controller (test, call site khác) — cùng nguyên tắc F12 B-2.
        if (request.getAmount() == null || request.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new AppException(ErrorCode.FINANCE_INVALID_PAYMENT_AMOUNT);
        }

        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        // F17 F: khoá ghi theo gói.
        entitlementsService.assertWriteAllowed(profileId);
        Client client = clientRepository.findByIdAndStatusAndProfileId(request.getClientId(), "ACTIVE", profileId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_CLIENT_NOT_FOUND));

        // msg#50 opt. OC B3 (OPEN_ITEMS N47-7, Q-OC-3 = b, 2026-09-17): lookup nay GATE việc ghi — invoiceId gửi lên mà không
        // thuộc (workspace, client) ⇒ 404 FINANCE_INVOICE_NOT_FOUND TRƯỚC khi lưu Payment. Bản F14 C (Decisions §4) ghi nguyên
        // văn id lạ và báo thành công trong khi hoá đơn không hề được đánh PAID — sổ tiền mang id của workspace khác, admin
        // tưởng đã thu. Hệ cũ lưu null; Java chọn báo lỗi rõ vì đây là đường tiền. Nhánh đánh PAID bên dưới vẫn best-effort.
        Invoice linkedInvoice = request.getInvoiceId() == null ? null
                : invoiceRepository.findByIdAndWorkspaceIdAndClientId(
                                request.getInvoiceId(), workspaceId, request.getClientId())
                        .orElseThrow(() -> new AppException(ErrorCode.FINANCE_INVOICE_NOT_FOUND));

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
                .build();
        payment = paymentRepository.save(payment);

        if (linkedInvoice != null) {
            try {
                linkedInvoice.setStatus(InvoiceStatus.PAID);
                invoiceRepository.save(linkedInvoice);
            } catch (RuntimeException e) {
                log.warn("finance.payment.invoice_status_flip_failed paymentId={} invoiceId={}",
                        payment.getId(), linkedInvoice.getId(), e);
            }
        }

        try {
            auditLogService.record(workspaceId, profileId, callerUserId,
                    "finance.payment_recorded", "Payment", payment.getId());
        } catch (RuntimeException e) {
            log.warn("finance.payment.audit_write_failed paymentId={}", payment.getId(), e);
        }

        return toResponse(payment);
    }

    @Override
    public void deletePayment(String callerUserId, String workspaceId, String paymentId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // F17 F: khoá ghi theo gói — phải đứng TRƯỚC delete() vì method này không có @Transactional (xem bên dưới).
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        entitlementsService.assertWriteAllowed(profileId);
        Payment payment = paymentRepository.findByIdAndWorkspaceId(paymentId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_PAYMENT_NOT_FOUND));
        // D8 — KHÔNG đảo ngược một status PAID mà payment này có thể đã gây ra; không có cơ sở diagram
        // nào cho hành vi đảo ngược đó, ghi lại như một giới hạn đã biết (checklist §1 D8).
        paymentRepository.delete(payment);
        try {
            // P7 D11 — deletePayment không có profileId trong scope (khác recordPayment). Resolve
            // TRONG khối try đã có: resolveProfileId ném khi Workspace.profileId null, và ở đây một
            // lỗi audit không được kéo theo rollback lệnh xoá đã chạy xong — đúng luật P7-8.
            //
            // P7 F1 — BỌC vì vế (b) của luật (javadoc AuditLogService), KHÔNG vì action này vô hại.
            // Vế (a) đúng: hàng Payment bị xoá cứng, mất vết hoàn toàn. Nhưng method này KHÔNG có
            // @Transactional, nên delete() ở trên đã commit xong rồi — để ném ở đây không rollback được
            // gì cả, chỉ trả 500 cho một thao tác đã thành công. ⚠️ Nghĩa là đây là một trong ba chỗ
            // luật không bảo vệ được; muốn an toàn thật phải kéo method vào @Transactional trước.
            auditLogService.record(workspaceId, profileId,
                    callerUserId, "finance.payment_deleted", "Payment", paymentId);
        } catch (RuntimeException e) {
            log.warn("finance.payment.delete_audit_write_failed paymentId={}", paymentId, e);
        }
    }

    @Override
    public List<PaymentResponse> getClientPayments(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        return paymentRepository.findByWorkspaceIdAndClientId(workspaceId, clientId).stream()
                .map(PaymentServiceImpl::toResponse)
                .toList();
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
