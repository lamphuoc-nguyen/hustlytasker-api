package xyz.hustlytasker.media.service;

/**
 * P8 Giai đoạn F — kho ảnh CÔNG KHAI.
 *
 * <h2>Bất biến của kho này, hẹp hơn hẳn {@code R2Storage} của F06</h2>
 * Method duy nhất ở đây NHẬN BYTE, tức nó cố ý làm điều mà javadoc {@code R2Storage} cấm. Sự khác
 * biệt nằm ở <b>byte nào</b>: {@code R2Storage} phục vụ bản gốc do người dùng tải lên (video hàng
 * GB — nên "không bao giờ đi qua VPS" là bắt buộc), còn ở đây chỉ có ảnh <b>đã xử lý xong</b>:
 * tối đa 1500×500 webp, thực tế vài chục KB. Kích thước bị chặn TRƯỚC khi tới đây, bởi
 * {@code MediaService}.
 *
 * <p>⚠️ <b>Đừng nới interface này để nhận stream hay file lớn.</b> Nếu một lúc nào đó cần đẩy file
 * lớn từ server, đó là một quyết định kiến trúc riêng (RAM của VPS là 2GB), không phải một tham số
 * thêm vào đây.
 */
public interface PublicImageStorage {

    /**
     * Ghi một object công khai và trả về URL đọc được từ internet.
     *
     * @param key   đường dẫn trong bucket, vd {@code avatar-abc123-1757000000000.webp}
     * @param bytes nội dung ĐÃ xử lý
     * @param contentType luôn là {@code image/webp} ở P8
     */
    String putPublicImage(String key, byte[] bytes, String contentType);
}
