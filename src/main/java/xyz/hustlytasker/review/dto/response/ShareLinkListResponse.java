package xyz.hustlytasker.review.dto.response;

import lombok.Builder;

import java.util.List;

/** RV F2 — {@code nextCursor} là chuỗi đục ({@code ReviewShareCursor}), null = hết trang. Cùng khuôn {@link ReviewTrashListResponse}. */
@Builder
public record ShareLinkListResponse(
        List<ShareLinkResponse> items,
        String nextCursor
) {
}
