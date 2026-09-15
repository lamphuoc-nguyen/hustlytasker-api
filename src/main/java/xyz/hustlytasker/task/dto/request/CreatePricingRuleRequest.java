package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.Map;

/**
 * AF G2 — thân {@code POST /api/v1/workspaces/{ws}/pricing-rules}. {@code config} nhận {@code Map} (Jackson từ chối scalar ở tầng
 * bind — P4-29, ⇒ 400 chung); nội dung validate bằng {@code PricingRuleConfig.parse} theo {@code ruleType} (D-AF-29) ⇒ 1350 kèm lý do.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreatePricingRuleRequest {

    @NotBlank(message = "name không được rỗng")
    @Size(max = 100, message = "name tối đa 100 ký tự")
    private String name;

    /** {@code null} = rule chung của workspace; khác null phải là client ACTIVE thuộc profile của workspace (1133). */
    private Integer clientId;

    @NotBlank(message = "ruleType là bắt buộc")
    private String ruleType;

    @NotNull(message = "config là bắt buộc")
    private Map<String, Object> config;

    /** {@code true} = đặt làm mặc định ngay trong cùng transaction (bỏ cờ của rule khác). Mặc định {@code false}. */
    private Boolean isDefault;

    @Min(value = 0, message = "sortOrder không được âm")
    private Integer sortOrder;
}
