package xyz.hustlytasker.task.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * AF G3 (Q-AF-3 = (c), D-AF-33) — port số học của {@code src/lib/pricing-engine.ts} hệ cũ, hàm thuần, không DB.
 *
 * <ul>
 *   <li><b>flat</b>: giá cố định, bỏ qua độ dài.</li>
 *   <li><b>per_minute</b>: {@code phút = ceil(giây / 60)}, {@code giá = phút × rate}, sàn {@code minimum*} (mặc định 0).</li>
 *   <li><b>tiered_duration</b>: tier ĐẦU TIÊN (đã sắp theo {@code maxSeconds} tăng) có {@code giây ≤ maxSeconds}; không tier nào ⇒
 *       tier cao nhất. Phụ trội khi tier có {@code extraBlockSeconds} và {@code extraPerBlock}/{@code extraWagePerBlock}:
 *       {@code ceil((giây − maxSeconds của tier NGAY TRƯỚC) / extraBlockSeconds) × extra*} — với tier cao nhất khi vượt mọi mốc,
 *       "tier ngay trước" là chính mốc cao nhất đó (đúng vòng lặp {@code previousMax} của hệ cũ).</li>
 * </ul>
 *
 * <p>Khác hệ cũ có chủ đích: {@code durationSeconds ≤ 0} với loại cần độ dài ⇒ {@link IllegalArgumentException} (service dịch sang
 * 1354) thay vì trả tier đầu/0 im lặng — "Dropbox không trả độ dài" là ca có thật ({@code QuickCreateMode.tsx:1094}) và giá sai im
 * lặng tệ hơn một lỗi 400. Không có {@code custom} (xem {@link PricingRuleType}).
 */
public final class PricingEngine {

    private PricingEngine() {
    }

    public static PriceQuote quote(PricingRuleConfig config, int durationSeconds) {
        if (config.needsDuration() && durationSeconds <= 0) {
            throw new IllegalArgumentException("durationSeconds phải > 0 với " + config.type().code());
        }
        return switch (config) {
            case PricingRuleConfig.Flat flat -> finish(flat.priceUSD(), flat.wageVND());
            case PricingRuleConfig.PerMinute pm -> perMinute(pm, durationSeconds);
            case PricingRuleConfig.Tiered tiered -> tiered(tiered, durationSeconds);
        };
    }

    private static PriceQuote perMinute(PricingRuleConfig.PerMinute pm, int durationSeconds) {
        BigDecimal minutes = BigDecimal.valueOf(ceilDiv(durationSeconds, 60));
        BigDecimal usd = minutes.multiply(pm.ratePerMinuteUSD());
        BigDecimal vnd = minutes.multiply(pm.wagePerMinuteVND());
        if (pm.minimumUSD() != null) {
            usd = usd.max(pm.minimumUSD());
        }
        if (pm.minimumVND() != null) {
            vnd = vnd.max(pm.minimumVND());
        }
        return finish(usd, vnd);
    }

    private static PriceQuote tiered(PricingRuleConfig.Tiered config, int durationSeconds) {
        List<PricingRuleConfig.Tier> sorted = config.tiers(); // record đã sắp lúc parse
        PricingRuleConfig.Tier matched = sorted.get(sorted.size() - 1);
        int previousMax = 0;
        for (int i = 0; i < sorted.size(); i++) {
            if (durationSeconds <= sorted.get(i).maxSeconds()) {
                matched = sorted.get(i);
                previousMax = i > 0 ? sorted.get(i - 1).maxSeconds() : 0;
                break;
            }
            previousMax = sorted.get(i).maxSeconds();
        }
        BigDecimal usd = matched.priceUSD();
        BigDecimal vnd = matched.wageVND();
        if (matched.hasExtra()) {
            int overflow = Math.max(0, durationSeconds - previousMax);
            BigDecimal blocks = BigDecimal.valueOf(ceilDiv(overflow, matched.extraBlockSeconds()));
            if (matched.extraPerBlock() != null) {
                usd = usd.add(blocks.multiply(matched.extraPerBlock()));
            }
            if (matched.extraWagePerBlock() != null) {
                vnd = vnd.add(blocks.multiply(matched.extraWagePerBlock()));
            }
        }
        return finish(usd, vnd);
    }

    private static PriceQuote finish(BigDecimal usd, BigDecimal vnd) {
        return new PriceQuote(usd.setScale(2, RoundingMode.HALF_UP), vnd.setScale(0, RoundingMode.HALF_UP));
    }

    /** {@code Math.ceil(a / b)} của hệ cũ cho số không âm, không đi qua double. */
    static long ceilDiv(long a, long b) {
        return (a + b - 1) / b;
    }
}
