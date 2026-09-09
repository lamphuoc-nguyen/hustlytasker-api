package xyz.hustlytasker.billing.entity;

/**
 * F17 §2.4-A.3 (2026-09-03): chu kỳ = THÁNG DƯƠNG LỊCH, bán cả tháng lẫn năm. "30 ngày" bị bác bỏ (12 kỳ ×
 * 30 = 360 ngày, ngày thu tiền trôi dần). Cột này phải có ngay trong V17 — thêm sau là ALTER lên bảng đang
 * giữ tiền thật. Trả năm = giá tháng-trả-năm × 12 (legacy {@code chargeAmountVND}).
 */
public enum BillingInterval {
    MONTH,
    YEAR
}
