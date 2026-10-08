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
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// F03-2: đối xứng với WorkspaceMemberGuardTest cho guard mới ở cấp Profile.
@ExtendWith(MockitoExtension.class)
class ProfileMemberGuardTest {

    @Mock
    private ProfileAccessRepository profileAccessRepository;

    @InjectMocks
    private ProfileMemberGuard profileMemberGuard;

    private ProfileAccess access(String userId, ProfileRole role) {
        return ProfileAccess.builder().userId(userId).profileId("p1").role(role).build();
    }

    @Test
    void ensureCanActOn_adminActingOnOwner_throwsTargetOutranksCaller() {
        AppException ex = assertThrows(AppException.class, () -> profileMemberGuard.ensureCanActOn(
                access("caller", ProfileRole.ADMIN), access("target", ProfileRole.OWNER)));
        assertEquals(ErrorCode.PROFILE_TARGET_OUTRANKS_CALLER, ex.getErrorCode());
    }

    @Test
    void ensureCanActOn_ownerActingOnOwner_doesNotThrow() {
        // Cố ý cho phép: nếu chặn cả trường hợp bằng nhau thì ensureNotLastOwner thành code chết.
        assertDoesNotThrow(() -> profileMemberGuard.ensureCanActOn(
                access("caller", ProfileRole.OWNER), access("target", ProfileRole.OWNER)));
    }

    @Test
    void ensureCanActOn_adminActingOnUser_doesNotThrow() {
        assertDoesNotThrow(() -> profileMemberGuard.ensureCanActOn(
                access("caller", ProfileRole.ADMIN), access("target", ProfileRole.USER)));
    }

    @Test
    void ensureNotLastOwner_targetNotOwner_doesNotThrowAndSkipsCountQuery() {
        assertDoesNotThrow(() -> profileMemberGuard.ensureNotLastOwner(access("u1", ProfileRole.USER)));

        verifyNoInteractions(profileAccessRepository);
    }

    /**
     * OC D2: guard cầm {@code pg_advisory_xact_lock} nên đòi transaction đang mở — unit test giả lập cờ đó qua
     * {@link TransactionSynchronizationManager} (không có DB thật); nhánh OWNER nào cũng phải đi qua lệnh khoá TRƯỚC lệnh đếm.
     */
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
        when(profileAccessRepository.countByProfileIdAndRole("p1", ProfileRole.OWNER)).thenReturn(2L);

        inTransaction(() -> assertDoesNotThrow(() -> profileMemberGuard.ensureNotLastOwner(access("u1", ProfileRole.OWNER))));

        InOrder inOrder = inOrder(profileAccessRepository);
        inOrder.verify(profileAccessRepository).acquireOwnersLock(ProfileMemberGuard.ownersLockKey("p1"));
        inOrder.verify(profileAccessRepository).countByProfileIdAndRole("p1", ProfileRole.OWNER);
    }

    @Test
    void ensureNotLastOwner_soleRemainingOwner_throwsProfileLastOwner() {
        when(profileAccessRepository.countByProfileIdAndRole("p1", ProfileRole.OWNER)).thenReturn(1L);

        inTransaction(() -> {
            AppException ex = assertThrows(AppException.class,
                    () -> profileMemberGuard.ensureNotLastOwner(access("u1", ProfileRole.OWNER)));
            assertEquals(ErrorCode.PROFILE_LAST_OWNER, ex.getErrorCode());
        });
    }

    // OC D2: ngoài transaction, advisory lock được thả ngay ⇒ guard vô nghĩa im lặng — phải ném thay vì đếm bừa.
    @Test
    void ensureNotLastOwner_outsideATransaction_failsLoudlyBeforeCounting() {
        assertThrows(IllegalStateException.class,
                () -> profileMemberGuard.ensureNotLastOwner(access("u1", ProfileRole.OWNER)));
        verifyNoInteractions(profileAccessRepository);
    }
}
