package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * AF G4 — thân {@code POST /api/v1/workspaces/{ws}/price-templates}. Hai giá đều tuỳ chọn (cột NULL, Neon có hàng {@code wageVND}
 * NULL) nhưng không được cả hai vắng — một mẫu giá không có giá nào là vô nghĩa (400 kèm lý do).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreatePriceTemplateRequest {

    @NotBlank(message = "name không được rỗng")
    @Size(max = 100, message = "name tối đa 100 ký tự")
    private String name;

    @PositiveOrZero(message = "priceUSD không được âm")
    private Double priceUSD;

    @PositiveOrZero(message = "wageVND không được âm")
    private Double wageVND;
}
