package xyz.hustlytasker.integration.scan;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.util.List;

/**
 * Adapter thật cho {@code app.integration.mock=false} (mặc định ở {@code application.yml} và prod).
 *
 * <h2>⚠️ CHƯA CÓ CLIENT THẬT — và bean này tồn tại CHÍNH VÌ THẾ</h2>
 * Client HTTP cho Google Drive / Dropbox / Frame.io chưa được viết: cả ba đều cần một OAuth app
 * đăng ký riêng với scope đọc file (scope {@code login} của Google hiện có <b>không</b> đủ), cộng
 * một đường callback để ghi {@code IntegrationToken} — thứ hiện <b>không tồn tại</b>, nên bảng đó
 * không bao giờ có hàng nào.
 *
 * <p><b>Vì sao ném lỗi lúc GỌI chứ không fail-fast lúc BOOT</b> (khác {@code R2StorageImpl} của F06,
 * và khác có chủ đích): mặc định của {@code application.yml} là {@code mock=false}, nên fail-fast ở
 * constructor sẽ khiến <b>toàn bộ ứng dụng không boot được</b> chỉ vì một tính năng phụ chưa xong.
 * F06 fail-fast được vì R2/Mux là hạ tầng cốt lõi của review; quét thư mục đám mây thì không.
 *
 * <p>Điều bean này bảo đảm là thứ bản cũ không có: gọi vào đây ở môi trường chưa cấu hình sẽ nhận
 * một <b>mã lỗi nói đúng sự thật</b> ({@code 1258}, HTTP 501), thay vì {@code 200} kèm 0 task.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.integration.mock", havingValue = "false", matchIfMissing = true)
public class CloudScannerImpl implements CloudScanner {

    @Override
    public List<ScannedFile> scan(String provider, String cloudLink, String accessToken) {
        log.warn("P2: yêu cầu quét provider={} nhưng chưa có client thật (app.integration.mock=false)", provider);
        throw new AppException(ErrorCode.INTEGRATION_SCAN_NOT_IMPLEMENTED);
    }
}
