package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import xyz.hustlytasker.task.dto.response.RemovedFrom;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UX core-flow D13 — {@link TaskPeople}: the marker comes from membership as it is now (a folder member row; the agency's
 * team for "where from"), never from a role table, and the notice rule is the "active member" one (member row, account not
 * LOCKED or CLIENT). Four people cases: a member, someone removed from the folder only, someone removed from the agency, a
 * locked account still on the folder.
 */
class TaskPeopleTest {

    private static final String WS = "ws-1";
    private static final String AGENCY = "agency-1";

    private TaskRepository taskRepository;
    private WorkspaceMemberRepository memberRepository;
    private ProfileAccessRepository accessRepository;
    private UserRepository userRepository;
    private TaskPeople people;

    @BeforeEach
    void setUp() {
        taskRepository = mock(TaskRepository.class);
        WorkspaceRepository workspaceRepository = mock(WorkspaceRepository.class);
        memberRepository = mock(WorkspaceMemberRepository.class);
        accessRepository = mock(ProfileAccessRepository.class);
        userRepository = mock(UserRepository.class);
        people = new TaskPeople(taskRepository, workspaceRepository, memberRepository, accessRepository, userRepository);
        when(workspaceRepository.findById(WS)).thenReturn(Optional.of(Workspace.builder().id(WS).profileId(AGENCY).build()));
        when(accessRepository.findByUserIdAndProfileId(anyString(), anyString())).thenReturn(Optional.empty());
    }

    private void folderMembers(String... userIds) {
        when(memberRepository.findByWorkspaceId(WS)).thenReturn(Arrays.stream(userIds)
                .map(id -> WorkspaceMember.builder().userId(id).workspaceId(WS).role(WorkspaceRole.MEMBER).build()).toList());
        for (String id : userIds) {
            when(memberRepository.existsByUserIdAndWorkspaceId(id, WS)).thenReturn(true);
        }
    }

    private void onTheTeam(String userId, ProfileRole role) {
        when(accessRepository.findByUserIdAndProfileId(userId, AGENCY)).thenReturn(Optional.of(
                ProfileAccess.builder().userId(userId).profileId(AGENCY).role(role).build()));
    }

    private User user(String id, String displayName, UserRole role) {
        User user = User.builder().id(id).username(id + "_login").displayName(displayName).role(role).build();
        when(userRepository.findById(id)).thenReturn(Optional.of(user));
        return user;
    }

    private void users(User... users) {
        when(userRepository.findAllById(any())).thenReturn(List.of(users));
    }

    private static TaskResponse task(String assigneeId, String managerId) {
        return TaskResponse.builder().id("t").workspaceId(WS).assigneeId(assigneeId).managerId(managerId).build();
    }

    @Test
    void aMemberIsNotMarked() {
        folderMembers("lan", "mai");

        TaskResponse res = people.mark(task("lan", "mai"));

        assertFalse(res.isAssigneeRemoved());
        assertNull(res.getAssigneeRemovedFrom());
        assertNull(res.getAssigneeRemovedName());
        assertFalse(res.isManagerRemoved());
        assertNull(res.getManagerRemovedFrom());
        assertNull(res.getManagerRemovedName());
        verify(userRepository, never()).findAllById(any());
    }

    @Test
    void removedFromTheFolderOnly_isFolder_withTheirName() {
        folderMembers("mai");
        onTheTeam("lan", ProfileRole.USER);
        users(user("lan", "  Lan  ", UserRole.USER));

        TaskResponse res = people.mark(task("lan", "mai"));

        assertTrue(res.isAssigneeRemoved());
        assertEquals(RemovedFrom.FOLDER, res.getAssigneeRemovedFrom());
        assertEquals("Lan", res.getAssigneeRemovedName());
        assertFalse(res.isManagerRemoved(), "the Manager is still on the folder");
    }

    @Test
    void removedFromTheAgency_isAgency_andTheNameFallsBackToTheUsername() {
        folderMembers("lan");
        users(user("mai", " ", UserRole.USER));

        TaskResponse res = people.mark(task("lan", "mai"));

        assertFalse(res.isAssigneeRemoved());
        assertTrue(res.isManagerRemoved());
        assertEquals(RemovedFrom.AGENCY, res.getManagerRemovedFrom());
        assertEquals("mai_login", res.getManagerRemovedName());
    }

    @Test
    void aClientRoleOnTheAgencyIsNotTheTeam() {
        folderMembers();
        onTheTeam("lan", ProfileRole.CLIENT);
        users(user("lan", "Lan", UserRole.USER));

        assertEquals(RemovedFrom.AGENCY, people.mark(task("lan", null)).getAssigneeRemovedFrom());
    }

    /** Locking is a platform admin's act, not a removal: the marker stays off, but the person is told nothing. */
    @Test
    void aLockedAccountStillOnTheFolderIsNotMarked_butIsNotAnActiveMember() {
        folderMembers("lan");
        user("lan", "Lan", UserRole.LOCKED);
        when(taskRepository.findById("t")).thenReturn(Optional.of(Task.builder().id("t").workspaceId(WS).build()));

        assertFalse(people.mark(task("lan", null)).isAssigneeRemoved());
        assertFalse(people.isActiveMember("lan", WS));
        assertFalse(people.mayBeTold("lan", "t"));
    }

    @Test
    void mayBeTold_onlyAnActiveMemberOfTheTasksFolder() {
        folderMembers("lan");
        user("lan", "Lan", UserRole.USER);
        user("gone", "Gone", UserRole.USER);
        user("client", "Client", UserRole.CLIENT);
        when(memberRepository.existsByUserIdAndWorkspaceId("client", WS)).thenReturn(true);
        when(taskRepository.findById("t")).thenReturn(Optional.of(Task.builder().id("t").workspaceId(WS).build()));
        when(taskRepository.findById("orphan")).thenReturn(Optional.of(Task.builder().id("orphan").build()));
        when(taskRepository.findById("deleted")).thenReturn(Optional.empty());

        assertTrue(people.mayBeTold("lan", "t"), "a member");
        assertFalse(people.mayBeTold("gone", "t"), "removed from the folder or the agency");
        assertFalse(people.mayBeTold("client", "t"), "a global CLIENT account, locked at every door");
        assertTrue(people.mayBeTold("gone", "orphan"), "no folder known: nothing to go by");
        assertTrue(people.mayBeTold("gone", "deleted"), "no task known: nothing to go by");
        assertTrue(people.mayBeTold("gone", null));
        assertTrue(people.mayBeTold(null, "t"));
    }

    @Test
    void aPageIsMarkedWithOneMemberQueryPerFolder_andNoneWhenNoRowHasAPerson() {
        folderMembers("mai");
        onTheTeam("lan", ProfileRole.USER);
        users(user("lan", "Lan", UserRole.USER));
        TaskListItemResponse removedEditor = TaskListItemResponse.builder().id("a").workspaceId(WS).assigneeId("lan").managerId("mai").build();
        TaskListItemResponse member = TaskListItemResponse.builder().id("b").workspaceId(WS).assigneeId("mai").build();
        TaskListItemResponse pool = TaskListItemResponse.builder().id("c").workspaceId(WS).build();

        PageImpl<TaskListItemResponse> page = new PageImpl<>(List.of(removedEditor, member, pool));
        assertTrue(page == people.markAll(page), "same page back");

        assertTrue(removedEditor.isAssigneeRemoved());
        assertEquals(RemovedFrom.FOLDER, removedEditor.getAssigneeRemovedFrom());
        assertEquals("Lan", removedEditor.getAssigneeRemovedName());
        assertFalse(removedEditor.isManagerRemoved());
        assertFalse(member.isAssigneeRemoved());
        assertFalse(pool.isAssigneeRemoved());
        assertFalse(pool.isManagerRemoved());
        verify(memberRepository, times(1)).findByWorkspaceId(WS);

        people.markAll(new PageImpl<>(List.of(TaskListItemResponse.builder().id("d").workspaceId(WS).build())));
        verify(memberRepository, times(1)).findByWorkspaceId(WS);
        assertNull(people.markAll(null));
    }
}
