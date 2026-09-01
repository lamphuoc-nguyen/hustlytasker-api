package xyz.hustlytasker.finance.service;

import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.response.InvoicePreviewResponse;
import xyz.hustlytasker.finance.dto.response.InvoiceResponse;
import xyz.hustlytasker.finance.dto.response.UnbilledTaskResponse;

import java.util.List;

/**
 * F14 Giai đoạn C — cụm 1/2 (msg#1-30) cộng {@code getClientInvoices}/{@code voidInvoice} (D8, không có
 * sequence coverage — xem checklist §1 D8 và §4 state diagram).
 */
public interface InvoiceService {

    /** msg#2-10 — gom task chưa bill trên toàn client family (root + sub-client) trong một workspace. */
    List<UnbilledTaskResponse> getUnbilledTasks(String callerUserId, String workspaceId, Integer clientId);

    /**
     * D8 — đọc-only, dùng CHUNG {@link CreateInvoiceRequest} và CÙNG công thức {@code totalDue = subtotal}
     * mà {@link #createInvoiceRecord} sẽ commit. Không claim, không trừ cọc, không khoá.
     */
    InvoicePreviewResponse calculateInvoicePreview(String callerUserId, String workspaceId,
                                                    CreateInvoiceRequest request);

    /** msg#14-30 — cụm lõi: tạo Invoice + InvoiceItem, claim task, trừ cọc, gửi email. */
    InvoiceResponse createInvoiceRecord(String callerUserId, String workspaceId, CreateInvoiceRequest request);

    /** D8 — danh sách hoá đơn của một client trong workspace. */
    List<InvoiceResponse> getClientInvoices(String callerUserId, String workspaceId, Integer clientId);

    /**
     * D8, xây từ ba annotation của state diagram (§3.5/§4) — KHÔNG có sequence coverage. Đảo ngược
     * task INVOICED→UNBILLED + hoàn {@code clientDepositDeducted}, dưới {@code pg_advisory_xact_lock}
     * để đảm bảo hoàn cọc tối đa một lần. Không chặn invoice đã PAID (D3, có chủ đích).
     */
    InvoiceResponse voidInvoice(String callerUserId, String workspaceId, String invoiceId);
}
