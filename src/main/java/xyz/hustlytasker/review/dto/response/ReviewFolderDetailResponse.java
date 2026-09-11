package xyz.hustlytasker.review.dto.response;

import lombok.Builder;

import java.util.List;

/**
 * RV G3 — {@code GET /api/v1/review/folders/{id}}. {@code breadcrumb} là tổ tiên từ gốc xuống, KHÔNG gồm chính thư mục; gốc
 * mang tên thật của hàng (client tự đặt nhãn hiển thị cho gốc). {@code deleted} đánh dấu tổ tiên đang trong thùng rác.
 */
@Builder
public record ReviewFolderDetailResponse(ReviewFolderResponse folder, List<Crumb> breadcrumb) {

    @Builder
    public record Crumb(String id, String name, boolean deleted) {
    }
}
