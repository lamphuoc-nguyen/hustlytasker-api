package xyz.hustlytasker.tenant.util;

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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// G5: unit test riêng cho D3's ensureNotLastOwner, cùng pattern WorkspaceAccessServiceImplTest.
@ExtendWith(MockitoExtension.class)
class WorkspaceMemberGuardTest {

    @Mock
    private WorkspaceMemberRepository workspaceMemberRepository;

    @InjectMocks
    private WorkspaceMemberGuard workspaceMemberGuard;

    @Test
    void ensureNotLastOwner_memberNotOwner_doesNotThrowAndSkipsCountQuery() {
        WorkspaceMember member = WorkspaceMember.builder().userId("u1").workspaceId("ws1").role(WorkspaceRole.MEMBER).build();

        assertDoesNotThrow(() -> workspaceMemberGuard.ensureNotLastOwner(member));

        // No-op path for non-OWNER roles must not even query the count — role check alone decides.
        verifyNoInteractions(workspaceMemberRepository);
    }

    @Test
    void ensureNotLastOwner_ownerWithAnotherOwnerRemaining_doesNotThrow() {
        WorkspaceMember member = WorkspaceMember.builder().userId("u1").workspaceId("ws1").role(WorkspaceRole.OWNER).build();
        when(workspaceMemberRepository.countByWorkspaceIdAndRole("ws1", WorkspaceRole.OWNER)).thenReturn(2L);

        assertDoesNotThrow(() -> workspaceMemberGuard.ensureNotLastOwner(member));
    }

    @Test
    void ensureNotLastOwner_soleRemainingOwner_throwsWorkspaceLastOwner() {
        WorkspaceMember member = WorkspaceMember.builder().userId("u1").workspaceId("ws1").role(WorkspaceRole.OWNER).build();
        when(workspaceMemberRepository.countByWorkspaceIdAndRole("ws1", WorkspaceRole.OWNER)).thenReturn(1L);

        AppException ex = assertThrows(AppException.class,
                () -> workspaceMemberGuard.ensureNotLastOwner(member));
        assertEquals(ErrorCode.WORKSPACE_LAST_OWNER, ex.getErrorCode());
    }
}
