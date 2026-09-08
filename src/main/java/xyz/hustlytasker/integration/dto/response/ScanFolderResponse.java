package xyz.hustlytasker.integration.dto.response;

/**
 * Kết quả một lượt quét.
 *
 * <p>Bản cũ trả {@code ResponseEntity<Void>}: client không có cách nào phân biệt "quét xong, thư
 * mục rỗng" với "quét xong, tạo 12 task" với "thật ra chẳng có gì chạy cả" — và trạng thái thứ ba
 * mới là trạng thái thật ở mọi lượt gọi. Ba con số dưới đây làm cho kết quả <b>kiểm chứng được</b>,
 * ở cả tầng test lẫn tầng người dùng.
 *
 * @param provider     provider đã nhận ra từ link
 * @param filesFound   số file lá quét được
 * @param tasksQueued  số row đã gửi sang {@code createTaskBatch}
 */
public record ScanFolderResponse(String provider, int filesFound, int tasksQueued) {}
