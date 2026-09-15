package xyz.hustlytasker.task.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** AF G4 — một mẫu giá. {@code priceUSD} là {@code null} với non-admin (hệ cũ {@code getTemplates}), {@code wageVND} ai cũng thấy. */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PriceTemplateResponse {

    private String id;
    private String name;
    private Double priceUSD;
    private Double wageVND;
    private Integer sortOrder;
    private LocalDateTime createdAt;
}
