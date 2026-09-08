package xyz.hustlytasker.integration.scan;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Adapter giả cho {@code app.integration.mock=true} — cùng vai trò {@code FakeR2Storage} của F06,
 * và cùng lý do: local/test không có OAuth app của Google Drive / Dropbox / Frame.io, nhưng
 * <b>đường đi từ link → cây file → lô task vẫn phải chạy thật và test được</b>.
 *
 * <p><b>Cây trả về là TIỀN ĐỊNH, không ngẫu nhiên</b> — test khẳng định trên đúng những tên file
 * này. Một adapter giả trả dữ liệu ngẫu nhiên sẽ buộc test phải khẳng định mơ hồ ("có vài task"),
 * và một khẳng định mơ hồ là thứ không bao giờ đỏ khi pipeline hỏng.
 *
 * <p>⚠️ Nó KHÔNG đọc {@code accessToken}: ở chế độ giả không có gì để xác thực. Điều đó có nghĩa
 * chế độ này <b>không</b> chứng minh được phần OAuth — xem javadoc {@link CloudScannerImpl}.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.integration.mock", havingValue = "true")
public class FakeCloudScanner implements CloudScanner {

    @Override
    public List<ScannedFile> scan(String provider, String cloudLink, String accessToken) {
        log.info("P2 FakeCloudScanner: quét giả provider={} link={}", provider, cloudLink);
        return List.of(
                new ScannedFile("shot_001.mp4", "/raw/shot_001.mp4", "video/mp4", 10_485_760L),
                new ScannedFile("shot_002.mp4", "/raw/shot_002.mp4", "video/mp4", 20_971_520L),
                new ScannedFile("brief.pdf", "/docs/brief.pdf", "application/pdf", 524_288L));
    }
}
