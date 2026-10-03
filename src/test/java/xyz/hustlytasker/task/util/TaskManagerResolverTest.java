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
 * Spec v2 §3: manager = người giao nếu còn là thành viên workspace đang hoạt động (role nào cũng được), ngược lại mọi
 * OWNER/ADMIN đang hoạt động.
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
        for (String id : List.of("boss", "gone", "owner-1", "admin-1")) {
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

        assertEquals(List.of("owner-1"), resolver.managersOf(WS, null));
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
        assertTrue(resolver.managersOf(null, "boss").isEmpty());
        verifyNoInteractions(workspaceMemberRepository, userRepository);
    }
}
