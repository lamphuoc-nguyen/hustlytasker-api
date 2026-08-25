package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.*;

// F05 B2: giá trị đích tường minh (không phải toggle mù !cũ) — 2 admin bấm cùng lúc vẫn ra kết quả
// xác định, không phụ thuộc thứ tự request tới server.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ToggleMarketplaceRequest {

    @NotNull(message = "open không được để trống")
    private Boolean open;
}
