package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Spec v2 §3 + QA VQ-16: manager = Manager của task (managerId) nếu vẫn chọn được làm Manager (OWNER/ADMIN đang hoạt động của
 * workspace), rồi người giao nếu còn là thành viên đang hoạt động (role nào cũng được), ngược lại mọi OWNER/ADMIN đang hoạt động.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskManagerResolverTest {

    private static final String WS = "ws-1";

    @Mock
    private WorkspaceMemberRepository workspaceMemberRepository;

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private TaskManagerResolver resolver;

    /** Every user id the tests mention, as a User row; absent ids are users that no longer exist. */
    private final Map<String, User> users = new HashMap<>();

    @BeforeEach
    void setUp() {
        for (String id : List.of("boss", "gone", "owner-1", "admin-1", "picked")) {
            user(id, UserRole.USER);
        }
        when(userRepository.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(users.get(inv.<String>getArgument(0))));
        when(userRepository.findAllById(any())).thenAnswer(inv -> {
            List<User> found = new ArrayList<>();
            for (String id : inv.<Collection<String>>getArgument(0)) {
                if (users.containsKey(id)) {
                    found.add(users.get(id));
                }
            }
            return found;
        });
    }

    private void user(String id, UserRole role) {
        users.put(id, User.builder().id(id).username(id).role(role).build());
    }

    private static Task task(String assignedById) {
        return Task.builder().id("t-1").workspaceId(WS).assignedById(assignedById).build();
    }

    private static Task task(String managerId, String assignedById) {
        return Task.builder().id("t-1").workspaceId(WS).managerId(managerId).assignedById(assignedById).build();
    }

    private static WorkspaceMember member(String userId, WorkspaceRole role) {
        return WorkspaceMember.builder().userId(userId).workspaceId(WS).role(role).build();
    }

    private void admins(WorkspaceMember... members) {
        when(workspaceMemberRepository.findByWorkspaceIdAndRoleIn(WS, Set.of(WorkspaceRole.OWNER, WorkspaceRole.ADMIN)))
                .thenReturn(List.of(members));
    }

    @Test
    void assignerStillInWorkspaceIsTheOnlyManager() {
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("boss", WS)).thenReturn(true);

        assertEquals(List.of("boss"), resolver.managersOf(task("boss")));
        // Không kéo danh sách admin khi người giao còn ở đó.
        verify(workspaceMemberRepository, never()).findByWorkspaceIdAndRoleIn(anyString(), any());
    }

    @Test
    void assignerWhoLeftFallsBackToOwnersAndAdmins() {
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("gone", WS)).thenReturn(false);
        admins(member("owner-1", WorkspaceRole.OWNER), member("admin-1", WorkspaceRole.ADMIN));

        assertEquals(List.of("owner-1", "admin-1"), resolver.managersOf(task("gone")));
    }

    // A locked account keeps its WorkspaceMember rows: it is still "a member" but no longer anyone's manager.
    @Test
    void lockedAssignerStillAMemberFallsBackToTheUnlockedOwnersAndAdmins() {
        user("boss", UserRole.LOCKED);
        user("admin-1", UserRole.LOCKED);
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("boss", WS)).thenReturn(true);
        admins(member("owner-1", WorkspaceRole.OWNER), member("admin-1", WorkspaceRole.ADMIN));

        assertEquals(List.of("owner-1"), resolver.managersOf(task("boss")));
    }

    @Test
    void anAssignerWhoseAccountIsGoneOrClientOnlyIsNotAManager() {
        users.remove("boss");
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(anyString(), any())).thenReturn(true);
        admins(member("owner-1", WorkspaceRole.OWNER));
        assertEquals(List.of("owner-1"), resolver.managersOf(task("boss")));

        user("boss", UserRole.CLIENT);
        assertEquals(List.of("owner-1"), resolver.managersOf(task("boss")));
    }

    // A few minutes' lock after five wrong passwords does not stop someone being the manager.
    @Test
    void aTemporaryLoginLockKeepsTheAssignerAsManager() {
        users.put("boss", User.builder().id("boss").username("boss").role(UserRole.USER)
                .lockedUntil(LocalDateTime.now().plusMinutes(15)).build());
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("boss", WS)).thenReturn(true);

        assertEquals(List.of("boss"), resolver.managersOf(task("boss")));
    }

    @Test
    void noAssignerFallsBackToOwnersAndAdmins() {
        admins(member("owner-1", WorkspaceRole.OWNER));

        assertEquals(List.of("owner-1"), resolver.managersOf(task(null)));
        verify(workspaceMemberRepository, never()).existsByUserIdAndWorkspaceId(any(), any());
    }

    @Test
    void fallbackListHasNoDuplicates() {
        admins(member("owner-1", WorkspaceRole.OWNER), member("owner-1", WorkspaceRole.OWNER));

        assertEquals(List.of("owner-1"), resolver.managersOf(WS, null, null));
    }

    @Test
    void workspaceWithoutAdminsYieldsEmptyList() {
        when(workspaceMemberRepository.findByWorkspaceIdAndRoleIn(eq(WS), any())).thenReturn(List.of());

        assertTrue(resolver.managersOf(task(null)).isEmpty());
        verify(userRepository, never()).findAllById(any());
    }

    @Test
    void nullTaskOrWorkspaceResolvesToNobody() {
        assertTrue(resolver.managersOf(null).isEmpty());
        assertTrue(resolver.managersOf(null, "picked", "boss").isEmpty());
        verifyNoInteractions(workspaceMemberRepository, userRepository);
    }
    // ---- QA VQ-16: the task's Manager comes first, while they could still be picked ------------------------------------

    /** The Manager's membership row, by role — what {@link TaskManagerResolver#canBeManager} reads. */
    private void managerRow(String userId, WorkspaceRole role) {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, WS)).thenReturn(Optional.of(member(userId, role)));
    }

    @Test
    void thePickedManagerComesBeforeTheAssigner() {
        managerRow("picked", WorkspaceRole.ADMIN);
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(anyString(), eq(WS))).thenReturn(true);

        assertEquals(List.of("picked"), resolver.managersOf(task("picked", "boss")));
        assertEquals(List.of("picked"), resolver.managersOf(WS, "picked", "boss"));
        verify(workspaceMemberRepository, never()).existsByUserIdAndWorkspaceId("boss", WS);
        verify(workspaceMemberRepository, never()).findByWorkspaceIdAndRoleIn(anyString(), any());
    }

    @Test
    void aPickedManagerWhoLeftFallsBackToTheAssigner() {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("picked", WS)).thenReturn(Optional.empty());
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("boss", WS)).thenReturn(true);

        assertEquals(List.of("boss"), resolver.managersOf(task("picked", "boss")));
    }

    @Test
    void aLockedPickedManagerFallsBackToTheAssigner() {
        user("picked", UserRole.LOCKED);
        managerRow("picked", WorkspaceRole.OWNER);
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(anyString(), eq(WS))).thenReturn(true);

        assertEquals(List.of("boss"), resolver.managersOf(task("picked", "boss")));
    }

    @Test
    void aPickedManagerWhoLeftWithNoAssignerFallsBackToTheActiveOwnersAndAdmins() {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("picked", WS)).thenReturn(Optional.empty());
        user("admin-1", UserRole.LOCKED);
        admins(member("owner-1", WorkspaceRole.OWNER), member("admin-1", WorkspaceRole.ADMIN));

        assertEquals(List.of("owner-1"), resolver.managersOf(task("picked", null)));
    }

    @Test
    void aPickedManagerWhoseAccountIsGoneFallsBackLikeOneWhoLeft() {
        users.remove("picked");
        managerRow("picked", WorkspaceRole.ADMIN);
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(anyString(), eq(WS))).thenReturn(true);
        admins(member("owner-1", WorkspaceRole.OWNER));

        assertEquals(List.of("owner-1"), resolver.managersOf(task("picked", null)));
    }

    /**
     * Review finding (VQ-16): a Manager demoted to MEMBER cannot open the task any more (TaskAccessGuard), so they stop being
     * its manager — the assigner (here an active admin who assigned the editor) hears instead.
     */
    @Test
    void aPickedManagerDemotedToMemberFallsBackToTheAssigner() {
        managerRow("picked", WorkspaceRole.MEMBER);
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(anyString(), eq(WS))).thenReturn(true);

        assertEquals(List.of("boss"), resolver.managersOf(task("picked", "boss")));
        assertEquals(List.of("boss"), resolver.managersOf(WS, "picked", "boss"));
    }

    @Test
    void aDemotedManagerWithNoAssignerFallsBackToTheOwnersAndAdmins() {
        managerRow("picked", WorkspaceRole.MEMBER);
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(anyString(), eq(WS))).thenReturn(true);
        admins(member("owner-1", WorkspaceRole.OWNER), member("admin-1", WorkspaceRole.ADMIN));

        assertEquals(List.of("owner-1", "admin-1"), resolver.managersOf(task("picked", null)));
    }

    /** Spec §3 keeps the assigner rule as it was (an active member, any role) — also when the assigner is that Manager. */
    @Test
    void aDemotedManagerWhoIsAlsoTheAssignerStillHearsAsTheAssigner() {
        managerRow("picked", WorkspaceRole.MEMBER);
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("picked", WS)).thenReturn(true);

        assertEquals(List.of("picked"), resolver.managersOf(task("picked", "picked")));
        verify(workspaceMemberRepository, never()).findByWorkspaceIdAndRoleIn(anyString(), any());
    }

    /** Who may be PICKED: an OWNER/ADMIN member whose account is active — not a MEMBER, an outsider, a locked admin. */
    @Test
    void onlyAnActiveOwnerOrAdminOfTheWorkspaceCanBePicked() {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("owner-1", WS))
                .thenReturn(Optional.of(member("owner-1", WorkspaceRole.OWNER)));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("admin-1", WS))
                .thenReturn(Optional.of(member("admin-1", WorkspaceRole.ADMIN)));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("boss", WS))
                .thenReturn(Optional.of(member("boss", WorkspaceRole.MEMBER)));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("gone", WS)).thenReturn(Optional.empty());

        assertTrue(resolver.canBeManager("owner-1", WS));
        assertTrue(resolver.canBeManager("admin-1", WS));
        assertFalse(resolver.canBeManager("boss", WS), "a MEMBER (editor) is not a manager");
        assertFalse(resolver.canBeManager("gone", WS), "not a member of this workspace");
        assertFalse(resolver.canBeManager("", WS));
        assertFalse(resolver.canBeManager(null, WS));
        assertFalse(resolver.canBeManager("owner-1", null));

        user("admin-1", UserRole.LOCKED);
        assertFalse(resolver.canBeManager("admin-1", WS), "a locked account is no one's manager");
    }
}
