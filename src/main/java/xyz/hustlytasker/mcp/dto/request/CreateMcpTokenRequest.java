package xyz.hustlytasker.mcp.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.mcp.entity.McpTokenScope;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateMcpTokenRequest {

    @NotBlank(message = "Vui lòng đặt tên cho token")
    @Size(max = 64, message = "Tên token tối đa 64 ký tự")
    private String name;

    /** Bắt buộc chọn tường minh — không có mặc định ở DTO (Q-BG7-1, D-BG7-10). */
    @NotNull(message = "Vui lòng chọn phạm vi của token")
    private McpTokenScope scope;

    /** 30, 90 hoặc 365. Bỏ trống ⇒ 90. Không có token vĩnh viễn (Q-BG7-1). */
    private Integer expiresInDays;
}
