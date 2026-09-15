package xyz.hustlytasker.task.pricing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * AF G3 (D-AF-33) — số học của {@link PricingEngine} đối chiếu đúng ví dụ trong javadoc {@code pricing-engine.ts} hệ cũ
 * ("Dr. Marwan tiered": 60s/25$ · 120s/25$ + 4$ mỗi 10s · 300s/50$ + 5$ mỗi 10s).
 */
class PricingEngineTest {

    private static final Map<String, Object> DR_MARWAN = Map.of("tiers", List.of(
            // cố ý không sắp sẵn — parser sắp
            Map.of("maxSeconds", 300, "priceUSD", 50, "wageVND", 500000, "extraPerBlock", 5, "extraBlockSeconds", 10,
                    "extraWagePerBlock", 50000),
            Map.of("maxSeconds", 60, "priceUSD", 25, "wageVND", 250000),
            Map.of("maxSeconds", 120, "priceUSD", 25, "wageVND", 250000, "extraPerBlock", 4, "extraBlockSeconds", 10,
                    "extraWagePerBlock", 40000)));

    private static PriceQuote tiered(int seconds) {
        return PricingEngine.quote(PricingRuleConfig.parse("tiered_duration", DR_MARWAN), seconds);
    }

    @Test
    void flatIgnoresDurationEvenZero() {
        PricingRuleConfig flat = PricingRuleConfig.parse("flat", Map.of("priceUSD", 25, "wageVND", 250000));
        assertEquals(new PriceQuote(new BigDecimal("25.00"), new BigDecimal("250000")), PricingEngine.quote(flat, 0));
        assertEquals(new PriceQuote(new BigDecimal("25.00"), new BigDecimal("250000")), PricingEngine.quote(flat, 999));
    }

    @Test
    void perMinuteRoundsUpToTheNextMinuteAndAppliesTheFloor() {
        PricingRuleConfig pm = PricingRuleConfig.parse("per_minute",
                Map.of("ratePerMinuteUSD", 15, "wagePerMinuteVND", 100000, "minimumUSD", 25, "minimumVND", 250000));
        // 30s ⇒ 1 phút ⇒ 15$ < sàn 25$ ⇒ 25$; VND 100 000 < 250 000 ⇒ 250 000
        assertEquals(new PriceQuote(new BigDecimal("25.00"), new BigDecimal("250000")), PricingEngine.quote(pm, 30));
        // 61s ⇒ 2 phút ⇒ 30$ / 200 000 (sàn VND 250 000 thắng)
        assertEquals(new PriceQuote(new BigDecimal("30.00"), new BigDecimal("250000")), PricingEngine.quote(pm, 61));
        // 180s ⇒ 3 phút, không sàn nào chạm
        assertEquals(new PriceQuote(new BigDecimal("45.00"), new BigDecimal("300000")), PricingEngine.quote(pm, 180));

        PricingRuleConfig noFloor = PricingRuleConfig.parse("per_minute", Map.of("ratePerMinuteUSD", 15, "wagePerMinuteVND", 100000));
        assertEquals(new PriceQuote(new BigDecimal("15.00"), new BigDecimal("100000")), PricingEngine.quote(noFloor, 1));
    }

    @Test
    void tieredMatchesTheFirstBracketAndChargesBlocksBeyondThePreviousBracket() {
        assertEquals(new BigDecimal("25.00"), tiered(45).priceUSD());
        assertEquals(new BigDecimal("25.00"), tiered(60).priceUSD());
        // 61s ⇒ tier 120: 25 + ceil(1/10) × 4 = 29
        assertEquals(new BigDecimal("29.00"), tiered(61).priceUSD());
        // 90s ⇒ 25 + ceil(30/10) × 4 = 37; VND 250 000 + 3 × 40 000
        assertEquals(new PriceQuote(new BigDecimal("37.00"), new BigDecimal("370000")), tiered(90));
        // 120s ⇒ 25 + 6 × 4 = 49
        assertEquals(new BigDecimal("49.00"), tiered(120).priceUSD());
        // 121s ⇒ tier 300: 50 + ceil(1/10) × 5 = 55
        assertEquals(new BigDecimal("55.00"), tiered(121).priceUSD());
    }

    @Test
    void beyondTheHighestBracketTheHighestTierAppliesWithItsOwnMaxAsPreviousMax() {
        // 400s > 300 ⇒ tier 300, previousMax = 300 (vòng lặp hệ cũ), overflow 100 ⇒ 10 block × 5 = 50 ⇒ 100
        assertEquals(new PriceQuote(new BigDecimal("100.00"), new BigDecimal("1000000")), tiered(400));
    }

    @Test
    void surchargeNeedsBothExtraPerBlockAndBlockSecondsLikeTheLegacyEngine() {
        PricingRuleConfig onlyWage = PricingRuleConfig.parse("tiered_duration", Map.of("tiers", List.of(
                Map.of("maxSeconds", 60, "priceUSD", 25, "wageVND", 250000, "extraBlockSeconds", 10, "extraWagePerBlock", 40000))));
        // extraPerBlock vắng ⇒ hệ cũ không cộng gì, kể cả VND
        assertEquals(new PriceQuote(new BigDecimal("25.00"), new BigDecimal("250000")), PricingEngine.quote(onlyWage, 90));
    }

    @Test
    void durationZeroIsAnErrorForRulesThatNeedIt() {
        assertThrows(IllegalArgumentException.class, () -> tiered(0));
        PricingRuleConfig pm = PricingRuleConfig.parse("per_minute", Map.of("ratePerMinuteUSD", 15, "wagePerMinuteVND", 100000));
        assertThrows(IllegalArgumentException.class, () -> PricingEngine.quote(pm, -5));
    }

    @Test
    void ceilDivNeverGoesThroughDouble() {
        assertEquals(0, PricingEngine.ceilDiv(0, 10));
        assertEquals(1, PricingEngine.ceilDiv(1, 10));
        assertEquals(1, PricingEngine.ceilDiv(10, 10));
        assertEquals(2, PricingEngine.ceilDiv(11, 10));
    }
}
