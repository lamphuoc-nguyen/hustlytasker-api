package xyz.hustlytasker.review.dto.response;

import lombok.Builder;

/**
 * P6 Giai đoạn E — kết quả của {@code deleteItems}.
 *
 * <p><b>{@code deleteBatchId} là thứ BẮT BUỘC phải trả về</b>, không phải trang trí: Giai đoạn F khôi
 * phục **theo {@code deleteBatchId}**, không theo id lẻ (msg#20 nguyên văn). Không trả nó ra thì client
 * chỉ còn cách gọi lại {@code listTrash} rồi đoán xem dòng nào vừa là của mình.
 *
 * <p>Ba con số đếm số hàng THỰC SỰ vừa được đóng dấu trong lượt này — hàng đã nằm sẵn trong thùng rác từ
 * trước không được đếm vào (xem hợp đồng idempotent ở {@code ReviewTrashService.deleteItems}). Cùng hình
 * dạng {@code PurgeStats} mà msg#35 vẽ cho nhánh purge.
 */
@Builder
public record DeleteReviewItemsResponse(
        String deleteBatchId,
        int folders,
        int assets,
        int versions
) {
}
