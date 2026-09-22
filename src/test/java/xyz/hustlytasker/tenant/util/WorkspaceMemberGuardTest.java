package xyz.hustlytasker.tenant.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.inOrder;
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

    /** OC D2: cùng lý do {@code ProfileMemberGuardTest.inTransaction} — guard đòi transaction đang mở cho advisory lock. */
    private void inTransaction(Runnable body) {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            body.run();
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void ensureNotLastOwner_ownerWithAnotherOwnerRemaining_doesNotThrow() {
        WorkspaceMember member = WorkspaceMember.builder().userId("u1").workspaceId("ws1").role(WorkspaceRole.OWNER).build();
        when(workspaceMemberRepository.countByWorkspaceIdAndRole("ws1", WorkspaceRole.OWNER)).thenReturn(2L);

        inTransaction(() -> assertDoesNotThrow(() -> workspaceMemberGuard.ensureNotLastOwner(member)));

        InOrder inOrder = inOrder(workspaceMemberRepository);
        inOrder.verify(workspaceMemberRepository).acquireOwnersLock(WorkspaceMemberGuard.ownersLockKey("ws1"));
        inOrder.verify(workspaceMemberRepository).countByWorkspaceIdAndRole("ws1", WorkspaceRole.OWNER);
    }

    @Test
    void ensureNotLastOwner_soleRemainingOwner_throwsWorkspaceLastOwner() {
        WorkspaceMember member = WorkspaceMember.builder().userId("u1").workspaceId("ws1").role(WorkspaceRole.OWNER).build();
        when(workspaceMemberRepository.countByWorkspaceIdAndRole("ws1", WorkspaceRole.OWNER)).thenReturn(1L);

        inTransaction(() -> {
            AppException ex = assertThrows(AppException.class,
                    () -> workspaceMemberGuard.ensureNotLastOwner(member));
            assertEquals(ErrorCode.WORKSPACE_LAST_OWNER, ex.getErrorCode());
        });
    }

    // OC D2: ngoài transaction, advisory lock được thả ngay ⇒ guard phải ném thay vì đếm bừa.
    @Test
    void ensureNotLastOwner_outsideATransaction_failsLoudlyBeforeCounting() {
        WorkspaceMember member = WorkspaceMember.builder().userId("u1").workspaceId("ws1").role(WorkspaceRole.OWNER).build();
        assertThrows(IllegalStateException.class, () -> workspaceMemberGuard.ensureNotLastOwner(member));
        verifyNoInteractions(workspaceMemberRepository);
    }
}
