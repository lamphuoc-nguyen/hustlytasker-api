package xyz.hustlytasker.tenant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.impl.WorkspaceAccessServiceImpl;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkspaceAccessServiceImplTest {

    @Mock
    private WorkspaceMemberRepository workspaceMemberRepository;

    // AF A3: verifyAccess nay tra Workspace.profileId rồi hỏi khoá LOCKED; mock trả Optional.empty ⇒ bỏ qua bước khoá.
    @Mock
    private WorkspaceRepository workspaceRepository;

    @Mock
    private ProfileQuotaPort profileQuotaPort;

    @InjectMocks
    private WorkspaceAccessServiceImpl workspaceAccessService;

    @Test
    void verifyAccess_notAMember_throwsGenericAccessDenied() {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("u1", "ws1")).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> workspaceAccessService.verifyAccess("u1", "ws1", WorkspaceRole.MEMBER));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
    }

    @Test
    void verifyAccess_memberBelowMinRole_throwsGenericAccessDenied() {
        WorkspaceMember member = WorkspaceMember.builder().userId("u1").workspaceId("ws1").role(WorkspaceRole.MEMBER).build();
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("u1", "ws1")).thenReturn(Optional.of(member));

        AppException ex = assertThrows(AppException.class,
                () -> workspaceAccessService.verifyAccess("u1", "ws1", WorkspaceRole.ADMIN));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
    }

    @Test
    void verifyAccess_memberMeetsMinRole_doesNotThrow() {
        WorkspaceMember member = WorkspaceMember.builder().userId("u1").workspaceId("ws1").role(WorkspaceRole.OWNER).build();
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("u1", "ws1")).thenReturn(Optional.of(member));

        assertDoesNotThrow(() -> workspaceAccessService.verifyAccess("u1", "ws1", WorkspaceRole.ADMIN));
    }
}
