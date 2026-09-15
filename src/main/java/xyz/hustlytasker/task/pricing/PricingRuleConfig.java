package xyz.hustlytasker.task.pricing;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AF G (D-AF-29) — hợp đồng dữ liệu của cột {@code PricingRule.config}, port từ {@code pricing-engine.ts} + {@code validateConfig}
 * của hệ cũ, <b>một parser dùng chung</b> cho validate lúc ghi và tính giá lúc đọc: không tồn tại config ghi được mà
 * {@link PricingEngine} không đọc được, và ngược lại.
 *
 * <h2>Luật (chặt hơn hệ cũ, và vì sao)</h2>
 * <ul>
 *   <li>Khoá lạ ở bất kỳ tầng nào ⇒ từ chối. Hệ cũ cho lọt (rồi {@code stripUsdFromConfig} lọc theo tên — AF-22). Đo Neon 2026-09-14:
 *       2 hàng thật, 4 tier, <b>không khoá lạ</b> ⇒ chặt ở cả đọc lẫn ghi không làm hỏng hàng nào.</li>
 *   <li>Số tiền là số {@code ≥ 0} (JSON number, không nhận chuỗi số); {@code maxSeconds}/{@code extraBlockSeconds} là số nguyên
 *       {@code > 0}. Hệ cũ chỉ kiểm {@code typeof === 'number'} và {@code ≥ 0}/{@code > 0}.</li>
 *   <li>{@code tiers}: 1..{@value #MAX_TIERS} tier, {@code maxSeconds} không trùng (engine sắp theo nó — hai tier cùng mốc là mơ hồ),
 *       {@code extraPerBlock > 0} đòi {@code extraBlockSeconds} (engine hệ cũ chỉ cộng phụ trội khi cả hai có).</li>
 *   <li>{@code custom} ⇒ từ chối (0 hàng Neon, UI hệ cũ không tạo được, engine là parser công thức — không port).</li>
 * </ul>
 * Record giữ giá trị đã chuẩn hoá và tier đã sắp; {@link #toMap(boolean)} sinh JSON chuẩn để ghi DB (đủ khoá) hoặc trả cho non-admin
 * (chỉ khoá VND — whitelist, D-AF-31).
 */
public sealed interface PricingRuleConfig permits PricingRuleConfig.Flat, PricingRuleConfig.PerMinute, PricingRuleConfig.Tiered {

    int MAX_TIERS = 20;
    /** Trần phòng số vô lý, không phải luật nghiệp vụ: 1 tỷ (USD hoặc VND) một video. */
    BigDecimal MAX_MONEY = new BigDecimal("1000000000");
    /** 1 000 000 giây ≈ 11,5 ngày video — đủ cho mọi thứ thật, chặn số rác. */
    int MAX_SECONDS = 1_000_000;

    PricingRuleType type();

    /** {@code true} nếu tính giá cần độ dài video ({@code per_minute}, {@code tiered_duration}); {@code flat} thì không. */
    boolean needsDuration();

    /** JSON chuẩn hoá. {@code includeUsd = false} ⇒ chỉ khoá VND (whitelist cho non-admin, D-AF-31). Khoá tuỳ chọn null bị bỏ. */
    Map<String, Object> toMap(boolean includeUsd);

    // ------------------------------------------------------------------------------------------------------------------------

    record Flat(BigDecimal priceUSD, BigDecimal wageVND) implements PricingRuleConfig {
        @Override
        public PricingRuleType type() {
            return PricingRuleType.FLAT;
        }

        @Override
        public boolean needsDuration() {
            return false;
        }

        @Override
        public Map<String, Object> toMap(boolean includeUsd) {
            Map<String, Object> out = new LinkedHashMap<>();
            if (includeUsd) {
                out.put("priceUSD", priceUSD);
            }
            out.put("wageVND", wageVND);
            return out;
        }
    }

    record PerMinute(BigDecimal ratePerMinuteUSD, BigDecimal wagePerMinuteVND,
                     BigDecimal minimumUSD, BigDecimal minimumVND) implements PricingRuleConfig {
        @Override
        public PricingRuleType type() {
            return PricingRuleType.PER_MINUTE;
        }

        @Override
        public boolean needsDuration() {
            return true;
        }

        @Override
        public Map<String, Object> toMap(boolean includeUsd) {
            Map<String, Object> out = new LinkedHashMap<>();
            if (includeUsd) {
                out.put("ratePerMinuteUSD", ratePerMinuteUSD);
            }
            out.put("wagePerMinuteVND", wagePerMinuteVND);
            if (includeUsd && minimumUSD != null) {
                out.put("minimumUSD", minimumUSD);
            }
            if (minimumVND != null) {
                out.put("minimumVND", minimumVND);
            }
            return out;
        }
    }

    record Tier(int maxSeconds, BigDecimal priceUSD, BigDecimal wageVND,
                BigDecimal extraPerBlock, Integer extraBlockSeconds, BigDecimal extraWagePerBlock) {

        /**
         * Đúng điều kiện cộng phụ trội của hệ cũ: {@code if (tier.extraPerBlock && tier.extraBlockSeconds)} — CẢ HAI có và khác 0.
         * {@code extraWagePerBlock} một mình không kích hoạt gì (hệ cũ cũng thế) — parser cho qua nhưng nó trơ.
         */
        boolean hasExtra() {
            return extraPerBlock != null && extraPerBlock.signum() > 0 && extraBlockSeconds != null && extraBlockSeconds > 0;
        }

        Map<String, Object> toMap(boolean includeUsd) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("maxSeconds", maxSeconds);
            if (includeUsd) {
                out.put("priceUSD", priceUSD);
            }
            out.put("wageVND", wageVND);
            if (includeUsd && extraPerBlock != null) {
                out.put("extraPerBlock", extraPerBlock);
            }
            if (extraBlockSeconds != null) {
                out.put("extraBlockSeconds", extraBlockSeconds);
            }
            if (extraWagePerBlock != null) {
                out.put("extraWagePerBlock", extraWagePerBlock);
            }
            return out;
        }
    }

    /** {@code tiers} đã sắp theo {@code maxSeconds} tăng dần. */
    record Tiered(List<Tier> tiers) implements PricingRuleConfig {
        public Tiered {
            tiers = List.copyOf(tiers);
        }

        @Override
        public PricingRuleType type() {
            return PricingRuleType.TIERED_DURATION;
        }

        @Override
        public boolean needsDuration() {
            return true;
        }

        @Override
        public Map<String, Object> toMap(boolean includeUsd) {
            List<Map<String, Object>> list = new ArrayList<>(tiers.size());
            for (Tier tier : tiers) {
                list.add(tier.toMap(includeUsd));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("tiers", list);
            return out;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------------

    /**
     * Parse + validate. {@code ruleType} là chuỗi cột; {@code raw} là map Jackson đã bind (client) hoặc đọc từ JSON đã lưu (DB).
     *
     * @throws PricingRuleConfigException lý do cụ thể, chỉ tới khoá sai
     */
    static PricingRuleConfig parse(String ruleType, Map<String, Object> raw) {
        PricingRuleType type = PricingRuleType.fromCode(ruleType)
                .orElseThrow(() -> new PricingRuleConfigException("ruleType không hợp lệ: " + ruleType));
        if (!type.supported()) {
            throw new PricingRuleConfigException("ruleType custom không được hỗ trợ");
        }
        if (raw == null) {
            throw new PricingRuleConfigException("config phải là object");
        }
        return switch (type) {
            case FLAT -> parseFlat(raw);
            case PER_MINUTE -> parsePerMinute(raw);
            case TIERED_DURATION -> parseTiered(raw);
            case CUSTOM -> throw new PricingRuleConfigException("ruleType custom không được hỗ trợ");
        };
    }

    private static Flat parseFlat(Map<String, Object> raw) {
        rejectUnknownKeys(raw, Set.of("priceUSD", "wageVND"), "");
        return new Flat(money(raw, "priceUSD", true, ""), money(raw, "wageVND", true, ""));
    }

    private static PerMinute parsePerMinute(Map<String, Object> raw) {
        rejectUnknownKeys(raw, Set.of("ratePerMinuteUSD", "wagePerMinuteVND", "minimumUSD", "minimumVND"), "");
        return new PerMinute(
                money(raw, "ratePerMinuteUSD", true, ""),
                money(raw, "wagePerMinuteVND", true, ""),
                money(raw, "minimumUSD", false, ""),
                money(raw, "minimumVND", false, ""));
    }

    private static Tiered parseTiered(Map<String, Object> raw) {
        rejectUnknownKeys(raw, Set.of("tiers"), "");
        Object tiersRaw = raw.get("tiers");
        if (!(tiersRaw instanceof List<?> list) || list.isEmpty()) {
            throw new PricingRuleConfigException("tiers phải là mảng có ít nhất 1 tier");
        }
        if (list.size() > MAX_TIERS) {
            throw new PricingRuleConfigException("tiers tối đa " + MAX_TIERS + " tier");
        }
        List<Tier> tiers = new ArrayList<>(list.size());
        Set<Integer> seenMax = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            String path = "tiers[" + i + "].";
            if (!(list.get(i) instanceof Map<?, ?> tierMap)) {
                throw new PricingRuleConfigException("tiers[" + i + "] phải là object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> tier = (Map<String, Object>) tierMap;
            rejectUnknownKeys(tier, Set.of("maxSeconds", "priceUSD", "wageVND", "extraPerBlock", "extraBlockSeconds",
                    "extraWagePerBlock"), path);
            int maxSeconds = seconds(tier, "maxSeconds", true, path);
            if (!seenMax.add(maxSeconds)) {
                throw new PricingRuleConfigException(path + "maxSeconds trùng với tier khác (" + maxSeconds + ")");
            }
            BigDecimal extraPerBlock = money(tier, "extraPerBlock", false, path);
            BigDecimal extraWagePerBlock = money(tier, "extraWagePerBlock", false, path);
            Integer extraBlockSeconds = tier.get("extraBlockSeconds") == null ? null : seconds(tier, "extraBlockSeconds", true, path);
            if (extraPerBlock != null && extraPerBlock.signum() > 0 && extraBlockSeconds == null) {
                throw new PricingRuleConfigException(path + "extraBlockSeconds là bắt buộc khi có extraPerBlock");
            }
            tiers.add(new Tier(maxSeconds, money(tier, "priceUSD", true, path), money(tier, "wageVND", true, path),
                    extraPerBlock, extraBlockSeconds, extraWagePerBlock));
        }
        tiers.sort(Comparator.comparingInt(Tier::maxSeconds));
        return new Tiered(tiers);
    }

    // ---- helpers -----------------------------------------------------------------------------------------------------------

    private static void rejectUnknownKeys(Map<String, Object> map, Set<String> allowed, String path) {
        for (String key : map.keySet()) {
            if (!allowed.contains(key)) {
                throw new PricingRuleConfigException("khoá không được hỗ trợ: " + path + key);
            }
        }
    }

    /** Số tiền: JSON number {@code ≥ 0}, tối đa {@link #MAX_MONEY}; vắng/null ⇒ {@code null} nếu không bắt buộc. */
    private static BigDecimal money(Map<String, Object> map, String key, boolean required, String path) {
        Object value = map.get(key);
        if (value == null) {
            if (required) {
                throw new PricingRuleConfigException(path + key + " là bắt buộc");
            }
            return null;
        }
        BigDecimal number = asDecimal(value, path + key);
        if (number.signum() < 0) {
            throw new PricingRuleConfigException(path + key + " phải ≥ 0");
        }
        if (number.compareTo(MAX_MONEY) > 0) {
            throw new PricingRuleConfigException(path + key + " vượt trần " + MAX_MONEY.toPlainString());
        }
        return number.stripTrailingZeros().scale() < 0 ? number.setScale(0) : number;
    }

    /** Số giây: JSON number nguyên {@code > 0}, tối đa {@link #MAX_SECONDS}. */
    private static int seconds(Map<String, Object> map, String key, boolean required, String path) {
        Object value = map.get(key);
        if (value == null) {
            if (required) {
                throw new PricingRuleConfigException(path + key + " là bắt buộc");
            }
            return 0;
        }
        BigDecimal number = asDecimal(value, path + key);
        if (number.signum() <= 0 || number.stripTrailingZeros().scale() > 0) {
            throw new PricingRuleConfigException(path + key + " phải là số nguyên > 0");
        }
        if (number.compareTo(BigDecimal.valueOf(MAX_SECONDS)) > 0) {
            throw new PricingRuleConfigException(path + key + " vượt trần " + MAX_SECONDS + " giây");
        }
        return number.intValueExact();
    }

    private static BigDecimal asDecimal(Object value, String label) {
        if (value instanceof BigDecimal d) {
            return d;
        }
        if (value instanceof BigInteger i) {
            return new BigDecimal(i);
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            return BigDecimal.valueOf(((Number) value).longValue());
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new PricingRuleConfigException(label + " phải là số hữu hạn");
            }
            return new BigDecimal(value.toString());
        }
        throw new PricingRuleConfigException(label + " phải là số");
    }
}
