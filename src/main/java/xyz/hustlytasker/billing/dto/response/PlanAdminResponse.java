package xyz.hustlytasker.billing.dto.response;

import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Bảng giá dưới góc nhìn admin — khác {@link PlanResponse} (bảng giá công khai) ở chỗ trả cả <b>id giá</b>
 * và <b>mốc đồng bộ</b>, để admin thấy được gói nào đang treo.
 *
 * <p>{@code priceSyncedAt == null} nghĩa là số tiền dưới đây mới chỉ là seed của migration, chưa từng đọc
 * về từ cổng — tức chưa chắc là số khách sẽ bị trừ. Đó là thứ duy nhất phân biệt "đã cấu hình" với
 * "trông như đã cấu hình", nên nó phải hiện ra chứ không nằm im trong DB.
 */
public record PlanAdminResponse(
        PlanCode code,
        String label,
        BigDecimal monthlyUsd,
        BigDecimal annualMonthlyUsd,
        BigDecimal extraSeatUsd,
        String monthPriceId,
        String yearPriceId,
        String seatMonthPriceId,
        String seatYearPriceId,
        LocalDateTime priceSyncedAt,
        boolean configured
) {
    public static PlanAdminResponse from(Plan p) {
        boolean configured = notBlank(p.getPaddlePriceIdMonth()) && notBlank(p.getPaddlePriceIdYear())
                && notBlank(p.getPaddleSeatPriceIdMonth()) && notBlank(p.getPaddleSeatPriceIdYear());
        return new PlanAdminResponse(p.getCode(), p.getLabel(), p.getMonthlyUsd(), p.getAnnualMonthlyUsd(),
                p.getExtraSeatUsd(), p.getPaddlePriceIdMonth(), p.getPaddlePriceIdYear(),
                p.getPaddleSeatPriceIdMonth(), p.getPaddleSeatPriceIdYear(), p.getPriceSyncedAt(), configured);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
