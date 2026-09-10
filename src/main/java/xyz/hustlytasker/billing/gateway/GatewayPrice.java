package xyz.hustlytasker.billing.gateway;

import xyz.hustlytasker.billing.entity.BillingInterval;

import java.math.BigDecimal;

/**
 * Một dòng giá ĐỌC VỀ từ cổng — nguồn sự thật của số tiền.
 *
 * <p>Tồn tại vì chốt 2026-09-10: admin chỉ cấu hình {@code priceId}, còn số tiền thì hệ thống đọc về từ
 * Paddle chứ không cho gõ tay. {@code amount} đã quy về ĐƠN VỊ TIỀN THẬT (Paddle trả minor units — 3500 =
 * $35.00 — việc chia đã làm ở adapter, cùng chỗ đã biết nhóm zero-decimal như VND/JPY/KRW).
 *
 * @param interval chu kỳ Paddle khai báo cho chính dòng giá này. Dùng để CHẶN ca gán nhầm: trỏ ô "giá tháng"
 *                 sang một price id chu kỳ năm là bán gói năm với giá tháng, và không có gì khác bắt được.
 */
public record GatewayPrice(
        String priceId,
        BigDecimal amount,
        String currency,
        BillingInterval interval
) {
}
