package xyz.hustlytasker.billing.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Admin nối một gói với catalog của cổng thanh toán.
 *
 * <p><b>Cố ý KHÔNG có trường số tiền nào</b> (chốt 2026-09-10). Admin chỉ trỏ gói sang các dòng giá; số tiền
 * do hệ thống đọc về từ cổng ngay trong lượt lưu, rồi cập nhật tiếp qua webhook {@code price.updated}. Thêm
 * một ô "giá" vào đây là dựng nguồn sự thật thứ hai cho tiền — thứ mà đối soát hằng đêm phải đi dọn.
 *
 * <p>Cả bốn id đều bắt buộc: một gói nối nửa vời (có giá tháng, thiếu giá năm) là một gói mà khách bấm mua
 * theo năm sẽ ăn {@code BILLING_PLAN_NOT_CONFIGURED} ở giữa luồng thanh toán.
 */
public record PlanPricesRequest(
        @NotBlank @Size(max = 100) String monthPriceId,
        @NotBlank @Size(max = 100) String yearPriceId,
        @NotBlank @Size(max = 100) String seatMonthPriceId,
        @NotBlank @Size(max = 100) String seatYearPriceId
) {
}
