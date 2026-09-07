package xyz.hustlytasker.integration.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import xyz.hustlytasker.integration.dto.request.ScanFolderRequest;
import xyz.hustlytasker.integration.entity.IntegrationToken;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.service.impl.ScanFolderServiceImpl;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.service.TaskService;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class ScanFolderServiceImplTest {

    @Mock
    private WorkspaceAccessService workspaceAccessService;

    @Mock
    private IntegrationTokenRepository tokenRepository;

    @Mock
    private TaskService taskService;

    @InjectMocks
    private ScanFolderServiceImpl scanFolderService;

    @Test
    void scanFolder_ShouldUseGoogleToken_WhenUrlIsGoogleDrive() {
        String workspaceId = "ws-123";
        String userId = "user-123";
        ScanFolderRequest request = new ScanFolderRequest();
        request.setCloudLink("https://drive.google.com/drive/folders/abcdef");

        IntegrationToken token = new IntegrationToken();
        token.setProvider("google");
        token.setAccessToken("enc-access-token");

        when(tokenRepository.findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, "google"))
                .thenReturn(Optional.of(token));

        scanFolderService.scanFolder(workspaceId, userId, request);

        verify(workspaceAccessService).verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        verify(tokenRepository).findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, "google");
        verify(taskService).createTaskBatch(eq(userId), eq(workspaceId), any(CreateTaskBatchRequest.class));
    }
}
