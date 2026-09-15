package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.PositiveOrZero;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * AF G3 (Q-AF-3 = (c)) — thân {@code POST /api/v1/workspaces/{ws}/pricing-rules/quote}. {@code ruleId} vắng ⇒ server chọn rule như
 * màn Velox hệ cũ ({@code QuickCreateMode.tsx:219-233}): rule của {@code clientId} hoặc rule chung, mặc định trước, rồi
 * {@code sortOrder}. {@code durationSeconds} bắt buộc {@code > 0} với per_minute/tiered_duration (1354), flat bỏ qua.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PricingQuoteRequest {

    private String ruleId;

    private Integer clientId;

    @PositiveOrZero(message = "durationSeconds không được âm")
    private Integer durationSeconds;
}
