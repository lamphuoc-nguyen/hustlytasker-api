package xyz.hustlytasker.task.pricing;

import java.util.Arrays;
import java.util.Optional;

/**
 * AF G (D-AF-29) — bốn loại rule của hệ cũ ({@code pricing-rule-actions.ts RuleType}); cột {@code PricingRule.ruleType} giữ chuỗi
 * {@link #code}, enum này chỉ là lớp đọc. {@link #CUSTOM} có mặt để nhận ra hàng cũ nếu có, nhưng <b>không được hỗ trợ</b>: đo Neon
 * 2026-09-14 có 0 hàng, UI hệ cũ không tạo được, và engine của nó là một parser công thức — không port thứ không ai dùng.
 */
public enum PricingRuleType {
    FLAT("flat"),
    PER_MINUTE("per_minute"),
    TIERED_DURATION("tiered_duration"),
    CUSTOM("custom");

    private final String code;

    PricingRuleType(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public boolean supported() {
        return this != CUSTOM;
    }

    public static Optional<PricingRuleType> fromCode(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(t -> t.code.equals(code.trim())).findFirst();
    }
}
