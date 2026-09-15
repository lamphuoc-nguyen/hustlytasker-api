package xyz.hustlytasker.task.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * AF G2 — một bảng giá. {@code config} là JSON chuẩn hoá: admin nhận đủ khoá; non-admin nhận <b>whitelist VND</b> của từng loại
 * (D-AF-31 — flat {@code wageVND} · per_minute {@code wagePerMinuteVND}/{@code minimumVND} · tiered
 * {@code tiers[].maxSeconds/wageVND/extraBlockSeconds/extraWagePerBlock}), không phải blacklist tên khoá như hệ cũ (AF-22).
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PricingRuleResponse {

    private String id;
    private String name;
    private Integer clientId;
    private String clientName;
    private String ruleType;
    private Map<String, Object> config;
    private Boolean isDefault;
    private Integer sortOrder;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
