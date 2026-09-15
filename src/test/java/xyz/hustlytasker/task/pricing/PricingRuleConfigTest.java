package xyz.hustlytasker.task.pricing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AF G2 (D-AF-29, D-AF-31) — hợp đồng config: parse chặt, whitelist VND cho non-admin. */
class PricingRuleConfigTest {

    private static PricingRuleConfigException reject(String type, Map<String, Object> raw) {
        return assertThrows(PricingRuleConfigException.class, () -> PricingRuleConfig.parse(type, raw));
    }

    @Test
    void acceptsEveryJsonNumberShapeJacksonProduces() {
        Map<String, Object> raw = new HashMap<>();
        raw.put("priceUSD", 25);                 // Integer
        raw.put("wageVND", 250000L);             // Long
        PricingRuleConfig.Flat a = (PricingRuleConfig.Flat) PricingRuleConfig.parse("flat", raw);
        assertEquals(new BigDecimal("25"), a.priceUSD());
        assertEquals(new BigDecimal("250000"), a.wageVND());

        raw.put("priceUSD", 25.5);               // Double
        raw.put("wageVND", new BigDecimal("250000.00"));
        PricingRuleConfig.Flat b = (PricingRuleConfig.Flat) PricingRuleConfig.parse("flat", raw);
        assertEquals(new BigDecimal("25.5"), b.priceUSD());
        assertEquals(0, b.wageVND().compareTo(new BigDecimal("250000")));
    }

    @Test
    void rejectsWrongTypesMissingKeysNegativesAndUnknownKeys() {
        assertTrue(reject("flat", Map.of("priceUSD", "25", "wageVND", 1)).getMessage().contains("priceUSD"));
        assertTrue(reject("flat", Map.of("wageVND", 1)).getMessage().contains("priceUSD là bắt buộc"));
        assertTrue(reject("flat", Map.of("priceUSD", -1, "wageVND", 1)).getMessage().contains("≥ 0"));
        assertTrue(reject("flat", Map.of("priceUSD", 1, "wageVND", 1, "extra", 1)).getMessage().contains("extra"));
        assertTrue(reject("per_minute", Map.of("ratePerMinuteUSD", 1)).getMessage().contains("wagePerMinuteVND"));
        assertTrue(reject("per_minute", Map.of("ratePerMinuteUSD", 1, "wagePerMinuteVND", 1, "minimumUSD", true))
                .getMessage().contains("minimumUSD"));
        assertTrue(reject("flat", null).getMessage().contains("object"));
    }

    @Test
    void rejectsCustomAndUnknownRuleTypes() {
        assertTrue(reject("custom", Map.of("formula", "1", "variables", Map.of())).getMessage().contains("custom"));
        assertTrue(reject("weird", Map.of()).getMessage().contains("ruleType"));
        assertTrue(reject(null, Map.of()).getMessage().contains("ruleType"));
    }

    @Test
    void tieredRulesAreStrict() {
        assertTrue(reject("tiered_duration", Map.of("tiers", List.of())).getMessage().contains("ít nhất 1"));
        assertTrue(reject("tiered_duration", Map.of("tiers", "nope")).getMessage().contains("mảng"));
        assertTrue(reject("tiered_duration", Map.of("tiers", List.of(5))).getMessage().contains("tiers[0] phải là object"));
        assertTrue(reject("tiered_duration", Map.of("tiers", List.of(Map.of("maxSeconds", 0, "priceUSD", 1, "wageVND", 1))))
                .getMessage().contains("tiers[0].maxSeconds"));
        assertTrue(reject("tiered_duration", Map.of("tiers", List.of(Map.of("maxSeconds", 1.5, "priceUSD", 1, "wageVND", 1))))
                .getMessage().contains("số nguyên"));
        assertTrue(reject("tiered_duration", Map.of("tiers", List.of(
                Map.of("maxSeconds", 60, "priceUSD", 1, "wageVND", 1),
                Map.of("maxSeconds", 60, "priceUSD", 2, "wageVND", 2)))).getMessage().contains("trùng"));
        assertTrue(reject("tiered_duration", Map.of("tiers", List.of(Map.of("maxSeconds", 60, "priceUSD", 1, "wageVND", 1, "odd", 1))))
                .getMessage().contains("tiers[0].odd"));
        assertTrue(reject("tiered_duration", Map.of("tiers", List.of(Map.of("maxSeconds", 60, "priceUSD", 1, "wageVND", 1,
                "extraPerBlock", 4)))).getMessage().contains("extraBlockSeconds"));
        assertTrue(reject("tiered_duration", Map.of("tiers", List.of(Map.of("maxSeconds", 60, "priceUSD", 1, "wageVND", 1,
                "extraPerBlock", 4, "extraBlockSeconds", 0)))).getMessage().contains("extraBlockSeconds"));
    }

    @Test
    void tiersAreSortedAndOptionalKeysStayOptional() {
        PricingRuleConfig.Tiered tiered = (PricingRuleConfig.Tiered) PricingRuleConfig.parse("tiered_duration", Map.of("tiers", List.of(
                Map.of("maxSeconds", 300, "priceUSD", 50, "wageVND", 500000),
                Map.of("maxSeconds", 60, "priceUSD", 25, "wageVND", 250000))));
        assertEquals(List.of(60, 300), tiered.tiers().stream().map(PricingRuleConfig.Tier::maxSeconds).toList());
        assertNull(tiered.tiers().get(0).extraPerBlock());
        assertNull(tiered.tiers().get(0).extraBlockSeconds());
        assertTrue(tiered.needsDuration());
    }

    @Test
    void nonAdminMapKeepsOnlyVndKeysPerType() {
        Map<String, Object> flat = PricingRuleConfig.parse("flat", Map.of("priceUSD", 25, "wageVND", 250000)).toMap(false);
        assertEquals(Map.of("wageVND", new BigDecimal("250000")), flat);

        Map<String, Object> pm = PricingRuleConfig.parse("per_minute",
                Map.of("ratePerMinuteUSD", 15, "wagePerMinuteVND", 100000, "minimumUSD", 25, "minimumVND", 250000)).toMap(false);
        assertEquals(List.of("wagePerMinuteVND", "minimumVND"), List.copyOf(pm.keySet()));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tiers = (List<Map<String, Object>>) PricingRuleConfig.parse("tiered_duration", Map.of("tiers", List.of(
                Map.of("maxSeconds", 120, "priceUSD", 25, "wageVND", 250000, "extraPerBlock", 4, "extraBlockSeconds", 10,
                        "extraWagePerBlock", 40000)))).toMap(false).get("tiers");
        assertEquals(List.of("maxSeconds", "wageVND", "extraBlockSeconds", "extraWagePerBlock"), List.copyOf(tiers.get(0).keySet()));
        assertFalse(tiers.get(0).containsKey("priceUSD"));

        // Admin thấy đủ và JSON chuẩn hoá đọc lại được bằng chính parser.
        Map<String, Object> full = PricingRuleConfig.parse("tiered_duration", Map.of("tiers", List.of(
                Map.of("maxSeconds", 120, "priceUSD", 25, "wageVND", 250000, "extraPerBlock", 4, "extraBlockSeconds", 10)))).toMap(true);
        assertEquals(PricingRuleType.TIERED_DURATION, PricingRuleConfig.parse("tiered_duration", full).type());
    }
}
