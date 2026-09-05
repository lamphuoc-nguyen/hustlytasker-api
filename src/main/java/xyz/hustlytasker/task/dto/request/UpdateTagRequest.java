package xyz.hustlytasker.task.dto.request;

import lombok.*;

/**
 * P8 E6 — thân của {@code PATCH /api/v1/workspaces/{workspaceId}/tags/{tagId}}.
 *
 * <p>⚠️ Hệ cũ kiểm ÍT hơn ở đường sửa so với đường tạo ({@code tag-actions.ts:100-102}): chỉ kiểm
 * rỗng, <b>không</b> kiểm trần 30 ký tự và <b>không</b> kiểm trùng tên. Giữ nguyên sự bất đối xứng
 * đó — thêm hai guard kia vào đây là SIẾT hành vi (§1.1), dù nó trông như dọn dẹp. Ghi ra để người
 * sau không tưởng là sót; xem `P8-17`.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateTagRequest {
    private String name;
}
