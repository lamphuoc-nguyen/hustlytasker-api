package xyz.hustlytasker.integration.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.integration.dto.request.ScanFolderRequest;
import xyz.hustlytasker.integration.dto.response.ScanFolderResponse;
import xyz.hustlytasker.integration.entity.IntegrationToken;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.scan.CloudScanner;
import xyz.hustlytasker.integration.service.impl.ScanFolderServiceImpl;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.service.TaskService;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P2 Giai đoạn C — các nhánh QUYẾT ĐỊNH của {@code scanFolder}, đo ở tầng method.
 *
 * <p>Đường đi đầy đủ (quét → tạo task thật trong DB) nằm ở {@code IntegrationScanIntegrationTest};
 * ở đây chỉ ghim những mệnh đề mà mock trả lời được: thứ tự guard, bóc provider, và "không gọi
 * xuống task khi không có gì để tạo".
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class ScanFolderServiceImplTest {

    private static final String WS = "ws-123";
    private static final String USER = "user-123";

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private IntegrationTokenRepository tokenRepository;
    @Mock private TokenEncryptionService tokenEncryptionService;
    @Mock private RateLimitService rateLimitService;
    @Mock private CloudScanner cloudScanner;
    @Mock private TaskService taskService;

    @InjectMocks private ScanFolderServiceImpl scanFolderService;

    private ScanFolderRequest request(String link) {
        ScanFolderRequest r = new ScanFolderRequest();
        r.setCloudLink(link);
        return r;
    }

    @BeforeEach
    void setUp() {
        when(rateLimitService.isCloudScanAllowed(anyString())).thenReturn(true);
    }

    @Test
    void scanFolder_withGoogleDriveLink_decryptsTheCallersOwnTokenAndQueuesOneTaskPerFile() {
        IntegrationToken token = new IntegrationToken();
        token.setProvider("google");
        token.setAccessToken("enc-access-token");
        when(tokenRepository.findByWorkspaceIdAndUserIdAndProvider(WS, USER, "google"))
                .thenReturn(Optional.of(token));
        when(tokenEncryptionService.decryptToken("enc-access-token")).thenReturn("plain-token");
        when(cloudScanner.scan(eq("google"), anyString(), eq("plain-token"))).thenReturn(List.of(
                new CloudScanner.ScannedFile("a.mp4", "/a.mp4", "video/mp4", 1L),
                new CloudScanner.ScannedFile("b.mp4", "/b.mp4", "video/mp4", 2L)));

        ScanFolderResponse response = scanFolderService.scanFolder(
                WS, USER, request("https://drive.google.com/drive/folders/abc"));

        assertEquals("google", response.provider());
        assertEquals(2, response.filesFound());
        assertEquals(2, response.tasksQueued());
        verify(workspaceAccessService).verifyAccess(USER, WS, WorkspaceRole.MEMBER);
        verify(taskService).createTaskBatch(eq(USER), eq(WS), any(CreateTaskBatchRequest.class));
    }

    /** Không có token ⇒ vẫn quét, coi như link công khai. Scanner nhận {@code null}. */
    @Test
    void scanFolder_withoutAnyStoredToken_stillScansAsAPublicLink() {
        when(tokenRepository.findByWorkspaceIdAndUserIdAndProvider(WS, USER, "dropbox"))
                .thenReturn(Optional.empty());
        when(cloudScanner.scan(eq("dropbox"), anyString(), eq(null))).thenReturn(List.of(
                new CloudScanner.ScannedFile("c.mp4", "/c.mp4", "video/mp4", 3L)));

        ScanFolderResponse response = scanFolderService.scanFolder(
                WS, USER, request("https://www.dropbox.com/scl/fo/xyz"));

        assertEquals("dropbox", response.provider());
        assertEquals(1, response.tasksQueued());
    }

    /**
     * Bản cũ trả về chuỗi {@code "unknown"} rồi <b>chạy tiếp</b> — đi tìm token của một provider tên
     * "unknown", "quét" nó, và trả 200. Một link gõ sai không được trông như quét xong.
     */
    @Test
    void scanFolder_withAnUnrecognisedLink_isRejectedAndNeverTouchesTheScanner() {
        AppException exception = assertThrows(AppException.class, () ->
                scanFolderService.scanFolder(WS, USER, request("https://example.com/some/folder")));

        assertEquals(ErrorCode.INTEGRATION_PROVIDER_UNSUPPORTED, exception.getErrorCode());
        verify(cloudScanner, never()).scan(anyString(), anyString(), any());
        verify(taskService, never()).createTaskBatch(anyString(), anyString(), any());
    }

    /** Trần đứng TRƯỚC mọi việc tốn kém — không đọc token, không gọi provider. */
    @Test
    void scanFolder_whenRateLimited_stopsBeforeReadingTokensOrCallingTheProvider() {
        when(rateLimitService.isCloudScanAllowed(USER)).thenReturn(false);

        AppException exception = assertThrows(AppException.class, () ->
                scanFolderService.scanFolder(WS, USER, request("https://drive.google.com/drive/folders/abc")));

        assertEquals(ErrorCode.TOO_MANY_REQUESTS, exception.getErrorCode());
        verify(tokenRepository, never()).findByWorkspaceIdAndUserIdAndProvider(anyString(), anyString(), anyString());
        verify(cloudScanner, never()).scan(anyString(), anyString(), any());
    }

    /**
     * Thư mục rỗng ⇒ KHÔNG gọi {@code createTaskBatch}. Bản cũ gọi nó với lô rỗng ở <b>mọi</b> lượt
     * quét — một no-op tiêu một lượt rate-limit của module task.
     */
    @Test
    void scanFolder_whenTheFolderIsEmpty_doesNotCallTaskBatchAtAll() {
        when(tokenRepository.findByWorkspaceIdAndUserIdAndProvider(WS, USER, "frameio"))
                .thenReturn(Optional.empty());
        when(cloudScanner.scan(eq("frameio"), anyString(), any())).thenReturn(List.of());

        ScanFolderResponse response = scanFolderService.scanFolder(
                WS, USER, request("https://app.frame.io/presentations/xyz"));

        assertEquals(0, response.filesFound());
        assertEquals(0, response.tasksQueued());
        verify(taskService, never()).createTaskBatch(anyString(), anyString(), any());
    }

    /** Guard workspace đứng trước cả trần — người ngoài không tiêu được quota của ai. */
    @Test
    void scanFolder_verifiesWorkspaceMembershipFirst() {
        org.mockito.Mockito.doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(USER, WS, WorkspaceRole.MEMBER);

        AppException exception = assertThrows(AppException.class, () ->
                scanFolderService.scanFolder(WS, USER, request("https://drive.google.com/drive/folders/abc")));

        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, exception.getErrorCode());
        verify(rateLimitService, never()).isCloudScanAllowed(anyString());
    }
}
