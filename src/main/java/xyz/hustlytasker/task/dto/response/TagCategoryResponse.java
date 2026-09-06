package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.task.entity.TagCategory;

import java.time.LocalDateTime;

/**
 * P8 Giai đoạn E — một tag.
 *
 * <p>Ba trường, khớp đúng {@code select} của hệ cũ ({@code tag-actions.ts:38}): {@code id},
 * {@code name}, {@code createdAt}. ⚠️ Cố ý KHÔNG trả {@code userId}/{@code profileId}/
 * {@code workspaceId} — chúng là trục tenant nội bộ, người gọi đã biết workspace của mình và không
 * cần biết id nội bộ của người khác.
 */
@Data
@Builder
public class TagCategoryResponse {

    private String id;
    private String name;
    private LocalDateTime createdAt;

    public static TagCategoryResponse fromEntity(TagCategory tag) {
        return TagCategoryResponse.builder()
                .id(tag.getId())
                .name(tag.getName())
                .createdAt(tag.getCreatedAt())
                .build();
    }
}
