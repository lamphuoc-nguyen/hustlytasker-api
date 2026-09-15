package xyz.hustlytasker.task.pricing;

/**
 * AF G (D-AF-29) — {@code config} không hợp loại rule. Message là lý do cụ thể, chỉ đường tới khoá sai
 * ({@code tiers[1].maxSeconds phải là số nguyên > 0}); service dịch sang {@code PRICING_RULE_CONFIG_INVALID} (1350) kèm lý do đó.
 * Unchecked để engine/parser thuần không kéo checked exception vào mọi caller.
 */
public class PricingRuleConfigException extends RuntimeException {

    public PricingRuleConfigException(String reason) {
        super(reason);
    }
}
