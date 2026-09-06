package xyz.hustlytasker.task.dto.request;

import lombok.*;

/**
 * P8 E6 — thân của {@code POST /api/v1/workspaces/{workspaceId}/tags}.
 *
 * <p>Không {@code @NotBlank}/{@code @Size}: hệ cũ trim TRƯỚC rồi mới kiểm rỗng và kiểm dài
 * ({@code tag-actions.ts:68-71}), nên một tên toàn khoảng trắng phải cho ra <i>"Tag name cannot be
 * empty"</i> chứ không phải lỗi bean-validation chung. Luật nằm trong service để giữ đúng thông điệp.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateTagRequest {
    private String name;
}
