package xyz.hustlytasker.integration.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.integration.dto.request.ScanFolderRequest;
import xyz.hustlytasker.integration.dto.response.ScanFolderResponse;
import xyz.hustlytasker.integration.entity.IntegrationToken;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.scan.CloudScanner;
import xyz.hustlytasker.integration.service.ScanFolderService;
import xyz.hustlytasker.integration.service.TokenEncryptionService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.service.TaskService;

import java.util.List;
import java.util.Optional;

/**
 * P2 Giai đoạn C — {@code POST /api/v1/workspaces/{workspaceId}/integrations/scan}.
 *
 * <h2>Trạng thái trước lượt vá 2026-09-08</h2>
 * Toàn bộ thân hàm là stub, trong khi <b>mọi ô của checklist đã đánh {@code [x]}</b>:
 * <ul>
 *   <li>{@code checkRateLimit(userId)} — <b>thân rỗng</b>, kèm chú thích {@code // Implement limit logic}.</li>
 *   <li>{@code recursiveScanFolder} — một dòng {@code log.info("Scanning folder: ...")}.</li>
 *   <li>{@code refreshTokenIfNeeded} — <b>không tồn tại</b>; chỉ có một comment nhắc tên nó.</li>
 *   <li>{@code runEngineV4} — gọi {@code createTaskBatch} với {@code rows = new ArrayList<>()},
 *       tức <b>luôn tạo 0 task</b> rồi trả {@code 200}.</li>
 *   <li>Provider không nhận ra ⇒ chuỗi {@code "unknown"} rồi <b>vẫn chạy tiếp</b>.</li>
 * </ul>
 * Kết quả tổng: endpoint báo thành công cho một việc chưa hề xảy ra. Đó là dạng hỏng khó phát hiện
 * nhất — không ai đi điều tra một lượt chạy "thành công".
 *
 * <h2>Lượt vá này làm gì, và KHÔNG làm gì</h2>
 * Đường đi <b>link → cây file → lô task</b> nay chạy thật và test được end-to-end qua
 * {@link CloudScanner} (khuôn {@code R2Storage} của F06). Client HTTP thật cho Google Drive /
 * Dropbox / Frame.io <b>vẫn chưa có</b> — nhưng nay đó là một điều <b>nói ra được</b>
 * ({@code 1258}, HTTP 501) thay vì một sự im lặng trông giống thành công.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScanFolderServiceImpl implements ScanFolderService {

    private final WorkspaceAccessService workspaceAccessService;
    private final IntegrationTokenRepository tokenRepository;
    private final TokenEncryptionService tokenEncryptionService;
    private final RateLimitService rateLimitService;
    private final CloudScanner cloudScanner;
    private final TaskService taskService;

    @Override
    public ScanFolderResponse scanFolder(String workspaceId, String userId, ScanFolderRequest request) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);

        // Trần ĐỨNG TRƯỚC mọi việc tốn kém — trước cả lượt đọc token và lượt gọi provider.
        if (!rateLimitService.isCloudScanAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // Link lạ ⇒ DỪNG. Bản cũ trả về "unknown" rồi đi tìm token của một provider tên "unknown",
        // quét nó, và báo thành công — một link gõ sai chính tả không được trông như quét xong.
        String provider = parseCloudLink(request.getCloudLink());
        if (provider == null) {
            throw new AppException(ErrorCode.INTEGRATION_PROVIDER_UNSUPPORTED);
        }

        // Token là của CÁ NHÂN người gọi trong workspace này — truy vấn mang cả ba cột, nên không
        // có đường nào lấy được token của người khác kể cả khi cùng workspace (ô "Bảo mật" của
        // Giai đoạn D). Không có token ⇒ vẫn quét được, coi như link công khai.
        String accessToken = tokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider)
                .map(IntegrationToken::getAccessToken)
                .map(tokenEncryptionService::decryptToken)
                .orElse(null);

        List<CloudScanner.ScannedFile> files = cloudScanner.scan(provider, request.getCloudLink(), accessToken);

        List<CreateTaskBatchRequest.Row> rows = files.stream()
                .map(f -> CreateTaskBatchRequest.Row.builder().title(f.name()).build())
                .toList();

        // Lô rỗng thì KHÔNG gọi xuống task: `createTaskBatch` với 0 row là một no-op tốn một lượt
        // rate-limit của module task, và bản cũ làm đúng chuyện đó ở MỌI lượt quét.
        if (rows.isEmpty()) {
            log.info("P2: quét provider={} không thấy file nào, không tạo task", provider);
            return new ScanFolderResponse(provider, 0, 0);
        }

        CreateTaskBatchRequest batch = new CreateTaskBatchRequest();
        batch.setSkipInvalid(true);
        batch.setRows(rows);
        taskService.createTaskBatch(userId, workspaceId, batch);

        log.info("P2: quét provider={} thấy {} file, đã gửi {} row sang createTaskBatch",
                provider, files.size(), rows.size());
        return new ScanFolderResponse(provider, files.size(), rows.size());
    }

    /**
     * Bóc provider từ link. Trả {@code null} khi không nhận ra — <b>không</b> trả chuỗi
     * {@code "unknown"} như bản cũ: một giá trị sentinel dạng chuỗi trông giống một provider hợp lệ
     * ở mọi chỗ dùng sau đó, và đó chính là cách nó đi lọt qua cả hàm.
     */
    private String parseCloudLink(String url) {
        if (url == null) {
            return null;
        }
        String lower = url.toLowerCase();
        if (lower.contains("drive.google.com")) return "google";
        if (lower.contains("dropbox.com")) return "dropbox";
        if (lower.contains("frame.io")) return "frameio";
        return null;
    }
}
