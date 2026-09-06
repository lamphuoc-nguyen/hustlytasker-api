package xyz.hustlytasker.review.dto.response;

import lombok.Builder;

import java.util.List;

/**
 * P6 Giai đoạn E, mục E3 — {@code listTrash(workspaceId, cursor)}.
 *
 * <p><b>{@code nextCursor} là chuỗi đục, KHÔNG phải offset</b> — checklist E3 nói rõ "phân trang cursor
 * như diagram vẽ (không phải {@code Pageable} offset)". Cùng khuôn {@code NotificationListResponse} của
 * F12: {@code null} = hết trang. Xem {@code ReviewTrashCursor} để biết bên trong nó có gì và vì sao.
 */
@Builder
public record ReviewTrashListResponse(
        List<ReviewTrashItemResponse> items,
        String nextCursor
) {
}
