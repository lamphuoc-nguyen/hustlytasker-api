package xyz.hustlytasker.integration.scan;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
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
 * <h2>Google Drive + Dropbox: THẬT — Frame.io: VẪN CHƯA CÓ</h2>
 * Google Drive (P2 lượt 2) và Dropbox (P2 lượt 3) nay gọi API thật, nhưng CHỈ với link THƯ MỤC —
 * đúng nghĩa "quét thư mục" của tính năng, và đúng mô hình PHẲNG của {@link CloudScanner} (không đệ
 * quy vào thư mục con — chỉ liệt kê MỘT cấp; đệ quy là việc của một lượt sau nếu cần). Frame.io ném
 * {@code 1258} như trước — token tĩnh, khác luồng OAuth của hai provider kia (xem
 * `P2_INTEGRATIONS_CHECKLIST.md`).
 *
 * <h2>Thiết kế chống SSRF — chốt với chủ dự án 2026-09-08</h2>
 * {@code cloudLink} là chuỗi người dùng nhập, KHÔNG BAO GIỜ được server fetch trực tiếp. Với Google,
 * chỉ dùng để trích ID thư mục bằng regex CHẶT (không khớp ⇒ 400) rồi gọi API bằng ID đó. Với
 * Dropbox, {@code cloudLink} còn được truyền NGUYÊN VĂN vào thân JSON của {@code list_folder} —
 * KHÔNG VI PHẠM ranh giới SSRF: server không tự issue HTTP request TỚI url đó, nó chỉ là một giá
 * trị dữ liệu trong request gửi tới host Dropbox hardcode; chính Dropbox mới là bên resolve URL đó.
 * Mọi lệnh gọi thật luôn tới base URL HARDCODE (`app.integration.{google,dropbox}.api-base-url`) —
 * không có cách nào khiến server gọi ra một host do người dùng chọn.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.integration.mock", havingValue = "false", matchIfMissing = true)
public class CloudScannerImpl implements CloudScanner {

    // Chỉ khớp link THƯ MỤC — file đơn lẻ (`/file/d/{id}`) hay Google Docs/Sheets/Slides không phải
    // là một "thư mục" để quét. `(?:u/\d+/)?` cho tài khoản phụ (`drive.google.com/drive/u/1/folders/...`).
    private static final Pattern GOOGLE_FOLDER_URL = Pattern.compile(
            "drive\\.google\\.com/drive/(?:u/\\d+/)?folders/([a-zA-Z0-9_-]+)");

    private static final String GOOGLE_FOLDER_MIME_TYPE = "application/vnd.google-apps.folder";

    // Chỉ khớp link chia sẻ THƯ MỤC — `scl/fo/` là định dạng hiện hành (2026), `sh/` là định dạng
    // cũ (vẫn còn sống thật trên nhiều link cũ). `scl/fi/` (file đơn lẻ) CỐ Ý không khớp — cùng lý
    // do Google chỉ nhận link thư mục. Không trích ID: khác Google, Dropbox nhận NGUYÊN VĂN URL làm
    // tham số {@code shared_link.url} của chính nó — server Dropbox mới là bên phân giải link, ta
    // chỉ cần xác nhận nó ĐÚNG HÌNH DẠNG một link thư mục Dropbox trước khi chuyển tiếp.
    private static final Pattern DROPBOX_FOLDER_URL = Pattern.compile("dropbox\\.com/(?:scl/fo|sh)/");

    private final RestClient driveApiClient;
    private final RestClient dropboxApiClient;
    private final int maxFilesPerScan;

    public CloudScannerImpl(
            @Value("${app.integration.google.api-base-url}") String googleApiBaseUrl,
            @Value("${app.integration.dropbox.api-base-url}") String dropboxApiBaseUrl,
            @Value("${app.integration.max-files-per-scan}") int maxFilesPerScan
    ) {
        this.driveApiClient = RestClient.builder().baseUrl(googleApiBaseUrl).build();
        this.dropboxApiClient = RestClient.builder().baseUrl(dropboxApiBaseUrl).build();
        this.maxFilesPerScan = maxFilesPerScan;
    }

    @Override
    public List<ScannedFile> scan(String provider, String cloudLink, String accessToken) {
        return switch (provider) {
            case "google" -> scanGoogleDriveFolder(cloudLink, accessToken);
            case "dropbox" -> scanDropboxFolder(cloudLink, accessToken);
            default -> {
                log.warn("P2: yêu cầu quét provider={} nhưng chưa có client thật (app.integration.mock=false)", provider);
                throw new AppException(ErrorCode.INTEGRATION_SCAN_NOT_IMPLEMENTED);
            }
        };
    }

    private List<ScannedFile> scanGoogleDriveFolder(String cloudLink, String accessToken) {
        Matcher matcher = GOOGLE_FOLDER_URL.matcher(cloudLink);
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
                if (GOOGLE_FOLDER_MIME_TYPE.equals(mimeType)) {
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

    /**
     * ⚠️ Không trích ID từ {@code cloudLink} — Dropbox nhận NGUYÊN VĂN url của link chia sẻ làm
     * tham số {@code shared_link.url}, tự phân giải phía server của họ (kèm xác minh {@code rlkey}
     * gắn trong chính url). {@code path: ""} là bắt buộc của chính API khi dùng {@code shared_link}
     * (liệt kê GỐC của thư mục được chia sẻ, không phải một thư mục con) — xem
     * {@code dropbox-api-spec/files.stone ListFolderArg}, đối chiếu 2026-09-08.
     */
    private List<ScannedFile> scanDropboxFolder(String cloudLink, String accessToken) {
        if (!DROPBOX_FOLDER_URL.matcher(cloudLink).find()) {
            throw new AppException(ErrorCode.INTEGRATION_LINK_FORMAT_INVALID);
        }

        // Dropbox files/list_folder KHÔNG có truy cập nặc danh — cùng lý do Google. Chưa nối tích
        // hợp ⇒ nói đúng lý do, không thử gọi rồi nhận 401 mù mờ.
        if (accessToken == null) {
            throw new AppException(ErrorCode.INTEGRATION_SCAN_NOT_IMPLEMENTED);
        }

        List<ScannedFile> result = new ArrayList<>();
        Map<String, Object> body = Map.of("path", "", "shared_link", Map.of("url", cloudLink));
        boolean first = true;
        String cursor = null;
        do {
            String path = first ? "/2/files/list_folder" : "/2/files/list_folder/continue";
            Object requestBody = first ? body : Map.of("cursor", cursor);
            first = false;

            Map<?, ?> response = dropboxApiClient.post()
                    .uri(path)
                    .header("Authorization", "Bearer " + accessToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    .body(Map.class);

            Object entriesRaw = response != null ? response.get("entries") : null;
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> entries = entriesRaw != null ? (List<Map<String, Object>>) entriesRaw : List.of();

            for (Map<String, Object> entry : entries) {
                // Khoá phân biệt kiểu union của Dropbox là chính chuỗi ".tag" — không phải lỗi gõ.
                String tag = (String) entry.get(".tag");
                if (!"file".equals(tag)) {
                    continue; // "folder" (thư mục con — mô hình PHẲNG) hoặc "deleted" — bỏ qua cả hai.
                }
                if (result.size() >= maxFilesPerScan) {
                    throw new AppException(ErrorCode.INTEGRATION_SCAN_TOO_MANY_FILES);
                }
                Number sizeNum = (Number) entry.get("size");
                long sizeBytes = sizeNum != null ? sizeNum.longValue() : 0L;
                result.add(new ScannedFile((String) entry.get("name"), (String) entry.get("id"), tag, sizeBytes));
            }

            boolean hasMore = response != null && Boolean.TRUE.equals(response.get("has_more"));
            cursor = hasMore ? (String) response.get("cursor") : null;
        } while (cursor != null);

        return result;
    }
}
