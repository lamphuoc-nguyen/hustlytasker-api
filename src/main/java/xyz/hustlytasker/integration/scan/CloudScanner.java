package xyz.hustlytasker.integration.scan;

import java.util.List;

/**
 * Cổng quét thư mục đám mây — đúng khuôn {@code R2Storage} của F06: một interface, hai impl chọn
 * bằng {@code app.integration.mock}.
 *
 * <p><b>Vì sao cần cổng này:</b> lượt P2 đầu tiên viết {@code recursiveScanFolder} thành một dòng
 * {@code log.info}, rồi gọi {@code taskService.createTaskBatch(...)} với danh sách row <b>rỗng</b>.
 * Endpoint trả {@code 200} và tạo <b>0 task</b> — tức nó báo thành công cho một việc chưa hề xảy ra.
 * Có cổng thì trạng thái "chưa có client thật" trở thành một điều <b>nói ra được</b>
 * ({@link CloudScannerImpl} ném mã lỗi riêng) thay vì một sự im lặng trông giống thành công.
 */
public interface CloudScanner {

    /**
     * Một file lá trong cây thư mục. Cố ý KHÔNG mô hình hoá thư mục thành node lồng nhau: thứ duy
     * nhất phía sau cần là danh sách file để đổ thành task, nên cây được làm phẳng ngay tại cổng và
     * đường dẫn giữ lại ở {@code path}.
     */
    record ScannedFile(String name, String path, String mimeType, long sizeBytes) {}

    /**
     * @param provider  khoá provider đã bóc từ link ({@code google}/{@code dropbox}/{@code frameio})
     * @param cloudLink link chia sẻ người dùng dán vào
     * @param accessToken token đã GIẢI MÃ của người gọi, hoặc {@code null} nếu link công khai
     * @return danh sách file đã làm phẳng, không bao giờ {@code null}
     */
    List<ScannedFile> scan(String provider, String cloudLink, String accessToken);
}
