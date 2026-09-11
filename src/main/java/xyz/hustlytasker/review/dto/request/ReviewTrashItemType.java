package xyz.hustlytasker.review.dto.request;

/**
 * P6 Giai đoạn E — loại của một phần tử trong {@code items[]} mà {@code deleteItems} / {@code restoreItems} nhận.
 *
 * <p>P6 cố ý chỉ có {@code FOLDER}/{@code ASSET}: version đi theo asset của nó qua đường subtree. <b>RV H4 thêm
 * {@code VERSION}</b> — chủ dự án chốt {@code Q-RV-16} (2026-09-11): xoá lẻ một version vào thùng rác, khôi phục được (UI
 * hệ cũ hứa 30 ngày). Version của một asset / thư mục cũng được chọn trong cùng lượt vẫn đi theo cha; chọn hết version
 * sống của một asset ⇒ xoá cả asset.
 *
 * <p>Các request khác dùng chung enum này ({@code MoveReviewItemsRequest}, sau này copy H6) chỉ nhận
 * {@code FOLDER}/{@code ASSET}; một id {@code VERSION} ở đó không khớp asset nào ⇒ {@code 1314}.
 */
public enum ReviewTrashItemType {
    FOLDER,
    ASSET,
    VERSION
}
