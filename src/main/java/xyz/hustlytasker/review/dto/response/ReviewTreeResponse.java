package xyz.hustlytasker.review.dto.response;

import lombok.Builder;

import java.util.List;

/**
 * RV G2 — {@code GET /api/v1/review/tree}: mọi thư mục sống của workspace, gồm cả gốc ({@code parentId} null), sắp theo tên.
 * {@code hasChildren} tính trên chính các hàng trả về — client dựng cây mà không phải hỏi thêm. {@code writable}: the caller
 * may upload and add subfolders here — always for admins; for an editor only inside their tasks' and projects' folders
 * (the folders above those are listed only as the way down).
 */
@Builder
public record ReviewTreeResponse(List<Node> folders) {

    @Builder
    public record Node(String id, String parentId, String name, boolean hasChildren, boolean writable) {
    }
}
