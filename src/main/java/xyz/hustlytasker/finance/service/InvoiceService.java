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

    /** msg#2-10 — gom task chưa bill trên toàn client family (root + sub-client) trong một workspace. Every period. */
    default List<UnbilledTaskResponse> getUnbilledTasks(String callerUserId, String workspaceId, Integer clientId) {
        return getUnbilledTasks(callerUserId, workspaceId, clientId, null);
    }

    /**
     * Payroll period round B (KE-HOACH-KY-LUONG §4.6) — {@code periodId}: null/blank or {@code all} (any case) = every
     * period (as before); {@value #WITHOUT_PERIOD} (any case) = the tasks without a period; an id = that period's tasks only, and the id must
     * name a period of this workspace (1603 otherwise, after the access check).
     */
    List<UnbilledTaskResponse> getUnbilledTasks(String callerUserId, String workspaceId, Integer clientId, String periodId);

    /** The {@code periodId} filter value that asks for the rows WITHOUT a period (same word as the task list filter). */
    String WITHOUT_PERIOD = "none";

    /**
     * D8 — đọc-only, dùng CHUNG {@link CreateInvoiceRequest} và CÙNG công thức mà {@link #createInvoiceRecord} sẽ
     * commit (QA R1 VQ-01): cọc trừ = {@code max(0, min(requested, depositBalance, subtotal))}, tính với số dư HIỆN TẠI;
     * {@code totalDue = subtotal − cọc trừ}, không âm. Không claim, không trừ cọc, không khoá.
     */
    InvoicePreviewResponse calculateInvoicePreview(String callerUserId, String workspaceId,
                                                    CreateInvoiceRequest request);

    /**
     * Invoice editor (V99) — the preview as the data of the PDF the client would receive (stamped PREVIEW, number "DRAFT"
     * unless a custom one is given): same checks and figures as {@link #calculateInvoicePreview}, nothing written. Rendered
     * by {@code InvoicePdfService.renderPreview}.
     */
    xyz.hustlytasker.portal.pdf.InvoicePdfData previewPdfData(String callerUserId, String workspaceId,
                                                              CreateInvoiceRequest request);

    /**
     * msg#14-30 — cụm lõi: tạo Invoice + InvoiceItem, claim task, trừ cọc, gửi email. QA R1 VQ-01: {@code totalDue} lưu
     * là {@code subtotal − clientDepositDeducted} (số cọc THỰC trừ, chặn ở mức subtotal), trong cùng transaction trừ cọc.
     * N82: lời gọi tới bản 4 tham số là self-call, không qua proxy — transaction phải mở ngay ở đây (cổng trần hoá đơn là
     * {@code MANDATORY}; trước đó bản này chạy không transaction nào).
     */
    @org.springframework.transaction.annotation.Transactional
    default InvoiceResponse createInvoiceRecord(String callerUserId, String workspaceId, CreateInvoiceRequest request) {
        return createInvoiceRecord(callerUserId, workspaceId, request, null);
    }

    /**
     * Invoice editor (V99) — create with an {@code Idempotency-Key} (the header; null/blank = none, every call issues an
     * invoice as before). The same key in the same workspace names ONE invoice: sent again with the same body it returns
     * that invoice as it is now (nothing re-claimed, re-deducted or re-sent); with another body it is refused (1634).
     */
    InvoiceResponse createInvoiceRecord(String callerUserId, String workspaceId, CreateInvoiceRequest request,
                                        String idempotencyKey);

    /** The partial unique index on {@code "Invoice" ("workspaceId", "idempotencyKey")} (V99), named in a lost race. */
    String IDEMPOTENCY_INDEX = "Invoice_workspaceId_idempotencyKey_key";

    /** The baseline unique index on {@code "Invoice" ("invoiceNumber")} — a keyed create's twin may lose on it first. */
    String NUMBER_INDEX = "Invoice_invoiceNumber_key";

    /** D8 — danh sách hoá đơn của một client trong workspace. Every period. */
    default List<InvoiceResponse> getClientInvoices(String callerUserId, String workspaceId, Integer clientId) {
        return getClientInvoices(callerUserId, workspaceId, clientId, null);
    }

    /**
     * Payroll period round B — the client's invoices, filtered like {@link #getUnbilledTasks(String, String, Integer, String)}:
     * null/blank or {@code all} = every period; {@value #WITHOUT_PERIOD} = invoices without a period; an id = that period's invoices (1603
     * when the id is not a period of this workspace).
     */
    List<InvoiceResponse> getClientInvoices(String callerUserId, String workspaceId, Integer clientId, String periodId);

    /**
     * D8, xây từ ba annotation của state diagram (§3.5/§4) — KHÔNG có sequence coverage. Đảo ngược
     * task INVOICED→UNBILLED + hoàn {@code clientDepositDeducted}, dưới {@code pg_advisory_xact_lock}
     * để đảm bảo hoàn cọc tối đa một lần. Chặn invoice đã PAID (D3, chốt Giai đoạn E) và — từ QA R1 review — invoice còn
     * bất kỳ khoản thu nào (thu một phần nay ở SENT): cả hai {@code FINANCE_INVOICE_ALREADY_PAID}, admin xoá khoản thu trước.
     * {@code recordPayment}/{@code deletePayment} giữ cùng advisory lock nên trạng thái PAID và tổng khoản thu đọc dưới khoá
     * là mới nhất. Hoá đơn mà task đã bị một lượt void trước nhả ra (hàng cũ do lỗi VQ-02) về VOID mà không hoàn cọc lần hai.
     */
    InvoiceResponse voidInvoice(String callerUserId, String workspaceId, String invoiceId);
}
