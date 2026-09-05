package xyz.hustlytasker.task.dto.request;

import lombok.*;

import java.util.List;

/**
 * P8 E8 — thân của {@code PUT /api/v1/tasks/{taskId}/tags}. Ngữ nghĩa <b>THAY THẾ TOÀN BỘ</b> tập
 * tag của task (D7: {@code deleteMany + createMany}), không phải thêm/bớt từng cái.
 *
 * <p>Danh sách rỗng là hợp lệ và có nghĩa "gỡ hết tag" — hệ cũ xử đúng vậy
 * ({@code tag-actions.ts:167-173}: xoá hết rồi chỉ tạo lại khi danh sách khác rỗng).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetTaskTagsRequest {
    private List<String> tagCategoryIds;
}
