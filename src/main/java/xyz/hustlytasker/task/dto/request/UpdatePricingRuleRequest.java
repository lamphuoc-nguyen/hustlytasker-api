package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * AF G2 (D-AF-30) — thân {@code PATCH /api/v1/workspaces/{ws}/pricing-rules/{id}}, ngữ nghĩa MERGE theo cờ {@code *Provided}
 * (khuôn {@code UpdateProfileSettingsRequest}, P8 D3): khoá vắng ⇒ không đụng; khoá có mặt (kể cả {@code null}) ⇒ ghi.
 * {@code clientId: null} = về rule chung. Hệ cũ kiểm {@code !== undefined} từng trường ({@code updatePricingRule}).
 *
 * <p>⚠️ Không thêm {@code @Setter} của Lombok — nó đè setter viết tay, cờ vĩnh viễn {@code false}, PATCH thành no-op im lặng.
 *
 * <p>Đổi {@code ruleType} mà không gửi {@code config} ⇒ 1350 (config cũ chắc chắn không hợp loại mới — hệ cũ để lọt).
 */
@Getter
@NoArgsConstructor
public class UpdatePricingRuleRequest {

    @Size(max = 100, message = "name tối đa 100 ký tự")
    private String name;
    private Integer clientId;
    private String ruleType;
    private Map<String, Object> config;
    private Boolean isDefault;
    @Min(value = 0, message = "sortOrder không được âm")
    private Integer sortOrder;

    private boolean nameProvided;
    private boolean clientIdProvided;
    private boolean ruleTypeProvided;
    private boolean configProvided;
    private boolean isDefaultProvided;
    private boolean sortOrderProvided;

    public void setName(String name) {
        this.name = name;
        this.nameProvided = true;
    }

    public void setClientId(Integer clientId) {
        this.clientId = clientId;
        this.clientIdProvided = true;
    }

    public void setRuleType(String ruleType) {
        this.ruleType = ruleType;
        this.ruleTypeProvided = true;
    }

    public void setConfig(Map<String, Object> config) {
        this.config = config;
        this.configProvided = true;
    }

    public void setIsDefault(Boolean isDefault) {
        this.isDefault = isDefault;
        this.isDefaultProvided = true;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
        this.sortOrderProvided = true;
    }

    public boolean isEmptyPatch() {
        return !nameProvided && !clientIdProvided && !ruleTypeProvided && !configProvided && !isDefaultProvided && !sortOrderProvided;
    }
}
