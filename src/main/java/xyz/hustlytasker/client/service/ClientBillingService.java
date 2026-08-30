package xyz.hustlytasker.client.service;

import java.math.BigDecimal;

/**
 * F14 D2 (2026-08-30) — cổng ghi DUY NHẤT vào {@code Client.depositBalance}. {@code client} sở hữu bảng
 * này; module khác muốn trừ/hoàn tiền cọc PHẢI gọi qua đây, không được mở {@code client::repository} rồi
 * tự {@code save()} — đúng nguyên tắc A1 của F05, cùng khuôn {@code AuditLogService} (F13 D3).
 *
 * <p>{@code finance} là caller DUY NHẤT — msg#26/#27 ({@code createInvoiceRecord}) và {@code voidInvoice}
 * (state diagram, {@code "hoàn clientDepositDeducted"}).
 *
 * <p><b>Cả hai method PHẢI chạy trong transaction đang mở của caller</b> ({@code Propagation.REQUIRED},
 * KHÔNG {@code REQUIRES_NEW}) — msg#24 (race guard của {@code createInvoiceRecord}) rollback cả
 * transaction phải kéo theo phần tính clamp ở đây. Impl không tự mở transaction mới, dựa vào caller đã
 * {@code @Transactional}.
 */
public interface ClientBillingService {

    /**
     * F14 D5 — trừ cọc để phát hành hoá đơn, CLAMP theo số dư hiện có:
     * {@code actual = max(0, min(requested, currentBalance))}. Trả về số THỰC đã trừ (khác {@code requested}
     * khi số dư không đủ) — {@code createInvoiceRecord} (msg#27) ghi số này vào
     * {@code Invoice.clientDepositDeducted}, không phải {@code requested}.
     *
     * <p><b>Atomic dưới một row lock</b> ({@code SELECT ... FOR UPDATE} rồi {@code UPDATE}, D2) — hai admin
     * phát hành hoá đơn đồng thời cho cùng một khách không thể cùng đọc một số dư cũ rồi cùng trừ (lost
     * update). {@code requested} phải {@code >= 0}, caller tự đảm bảo trước khi gọi (không validate lại ở
     * đây — đây là cổng ghi, không phải cổng validate input người dùng).
     */
    BigDecimal deductForInvoice(Integer clientId, BigDecimal requested);

    /**
     * F14 D3/D5 — hoàn cọc khi {@code voidInvoice} đảo ngược hiệu lực một hoá đơn. {@code amount} là
     * {@code Invoice.clientDepositDeducted} đã ghi lúc tạo — caller (finance) chịu trách nhiệm coi
     * {@code null} như 0 (D5) TRƯỚC khi gọi; method này no-op an toàn nếu nhận {@code null} hoặc {@code <= 0}.
     */
    void refund(Integer clientId, BigDecimal amount);
}
