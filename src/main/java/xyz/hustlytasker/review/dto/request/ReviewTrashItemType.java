package xyz.hustlytasker.review.dto.request;

/**
 * P6 Giai đoạn E — loại của một phần tử trong {@code items[]} mà {@code deleteItems} nhận.
 *
 * <p><b>Chỉ hai giá trị, và {@code VERSION} CỐ Ý không có.</b> State diagram gộp cả ba entity vào một
 * máy trạng thái tên "Review item", nên đọc lướt sẽ tưởng cả ba đều là thứ người dùng chọn được. Nhưng
 * class diagram chỉ vẽ {@code TeamTrash} thao tác trên cây thư mục + file, và không sequence nào vẽ một
 * người bấm xoá đúng một VERSION lẻ. Version đi theo asset của nó — {@code deleteItems} vẫn đóng dấu
 * {@code deletedAt}/{@code deleteBatchId} lên từng version (đúng ba nhãn cạnh
 * "{@code deletedAt + deleteBatchId}" của class diagram), nhưng qua đường subtree chứ không qua
 * {@code items[]}.
 *
 * <p>Mở thêm {@code VERSION} là **thêm một bước vào luồng** (§1.1) — hỏi trước, đừng suy.
 */
public enum ReviewTrashItemType {
    FOLDER,
    ASSET
}
