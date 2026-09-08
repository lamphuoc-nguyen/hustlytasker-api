package xyz.hustlytasker.integration.scan;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adapter thật cho {@code app.integration.mock=false} (mặc định ở {@code application.yml} và prod).
 *
 * <h2>Google Drive: THẬT (P2 lượt 2, pilot) — Dropbox/Frame.io: VẪN CHƯA CÓ</h2>
 * Client HTTP cho Dropbox/Frame.io chưa được viết — ném {@code 1258} như trước. Google Drive nay gọi
 * thật Drive API v3, nhưng CHỈ với link THƯ MỤC (`drive.google.com/drive/folders/{id}`) — đúng nghĩa
 * "quét thư mục" của tính năng, và đúng mô hình PHẲNG của {@link CloudScanner} (không đệ quy vào thư
 * mục con — chỉ liệt kê MỘT cấp; đệ quy là việc của một lượt sau nếu cần, không phải lượt này).
 *
 * <h2>Thiết kế chống SSRF — chốt với chủ dự án 2026-09-08</h2>
 * {@code cloudLink} là chuỗi người dùng nhập, KHÔNG BAO GIỜ được server fetch trực tiếp — chỉ dùng
 * để trích ID thư mục bằng regex CHẶT (khớp đúng dạng URL Google Drive, không khớp ⇒ 400). Mọi lệnh
 * gọi thật luôn tới base URL HARDCODE (`app.integration.google.api-base-url`, mặc định
 * {@code www.googleapis.com}) — không có cách nào khiến server gọi ra một host do người dùng chọn.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.integration.mock", havingValue = "false", matchIfMissing = true)
public class CloudScannerImpl implements CloudScanner {

    // Chỉ khớp link THƯ MỤC — file đơn lẻ (`/file/d/{id}`) hay Google Docs/Sheets/Slides không phải
    // là một "thư mục" để quét. `(?:u/\d+/)?` cho tài khoản phụ (`drive.google.com/drive/u/1/folders/...`).
    private static final Pattern FOLDER_URL = Pattern.compile(
            "drive\\.google\\.com/drive/(?:u/\\d+/)?folders/([a-zA-Z0-9_-]+)");

    private static final String FOLDER_MIME_TYPE = "application/vnd.google-apps.folder";

    private final RestClient driveApiClient;
    private final int maxFilesPerScan;

    public CloudScannerImpl(
            @Value("${app.integration.google.api-base-url}") String apiBaseUrl,
            @Value("${app.integration.max-files-per-scan}") int maxFilesPerScan
    ) {
        this.driveApiClient = RestClient.builder().baseUrl(apiBaseUrl).build();
        this.maxFilesPerScan = maxFilesPerScan;
    }

    @Override
    public List<ScannedFile> scan(String provider, String cloudLink, String accessToken) {
        if (!"google".equals(provider)) {
            log.warn("P2: yêu cầu quét provider={} nhưng chưa có client thật (app.integration.mock=false)", provider);
            throw new AppException(ErrorCode.INTEGRATION_SCAN_NOT_IMPLEMENTED);
        }
        return scanGoogleDriveFolder(cloudLink, accessToken);
    }

    private List<ScannedFile> scanGoogleDriveFolder(String cloudLink, String accessToken) {
        Matcher matcher = FOLDER_URL.matcher(cloudLink);
        if (!matcher.find()) {
            throw new AppException(ErrorCode.INTEGRATION_LINK_FORMAT_INVALID);
        }
        String folderId = matcher.group(1);

        // Drive API v3 KHÔNG có truy cập nặc danh — khác các provider có thể có link "public" fetch
        // được không cần token. Chưa nối tích hợp ⇒ nói đúng lý do, không thử gọi rồi nhận 401 mù mờ.
        if (accessToken == null) {
            throw new AppException(ErrorCode.INTEGRATION_SCAN_NOT_IMPLEMENTED);
        }

        List<ScannedFile> result = new ArrayList<>();
        String pageToken = null;
        do {
            String finalPageToken = pageToken;
            Map<?, ?> response = driveApiClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/drive/v3/files")
                            .queryParam("q", "'" + folderId + "' in parents and trashed = false")
                            .queryParam("fields", "nextPageToken,files(id,name,mimeType,size)")
                            .queryParam("pageSize", 100)
                            .queryParam("supportsAllDrives", true)
                            .queryParam("includeItemsFromAllDrives", true)
                            .queryParamIfPresent("pageToken", java.util.Optional.ofNullable(finalPageToken))
                            .build())
                    .header("Authorization", "Bearer " + accessToken)
                    .retrieve()
                    .body(Map.class);

            Object filesRaw = response != null ? response.get("files") : null;
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> files = filesRaw != null ? (List<Map<String, Object>>) filesRaw : List.of();

            for (Map<String, Object> f : files) {
                String mimeType = (String) f.get("mimeType");
                if (FOLDER_MIME_TYPE.equals(mimeType)) {
                    continue; // Thư mục con — mô hình PHẲNG, không đệ quy (xem javadoc lớp).
                }
                if (result.size() >= maxFilesPerScan) {
                    throw new AppException(ErrorCode.INTEGRATION_SCAN_TOO_MANY_FILES);
                }
                String sizeStr = (String) f.get("size"); // vắng mặt với Google Docs/Sheets/Slides gốc
                long sizeBytes = sizeStr != null ? Long.parseLong(sizeStr) : 0L;
                result.add(new ScannedFile((String) f.get("name"), (String) f.get("id"), mimeType, sizeBytes));
            }

            pageToken = response != null ? (String) response.get("nextPageToken") : null;
        } while (pageToken != null);

        return result;
    }
}
