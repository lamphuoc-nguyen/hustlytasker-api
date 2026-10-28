package xyz.hustlytasker.task;

import xyz.hustlytasker.support.AbstractIntegrationTest;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BUG-S2-010 against real Postgres: a task whose project is in the Trash leaves the workspace-wide task list (with and
 * without the other filters), the title search, the Calendar and the Production analytics; restoring the project brings it back. Tasks with no project and tasks
 * of live projects are untouched.
 */
class TaskListTrashedProjectIntegrationTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired TaskRepository taskRepository;

    @Test
    void aTrashedProjectsTasksLeaveTheListsAndComeBackOnRestore() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("tp_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("tp_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newMember(ws, "tp_admin", WorkspaceRole.ADMIN);
        User editor = newMember(ws, "tp_editor", WorkspaceRole.MEMBER);
        User owner = newMember(ws, "tp_owner", WorkspaceRole.OWNER);
        Client live = newClient(profile);
        Client trashed = newClient(profile);

        Task inLive = newTask(ws, live, "zz-live", editor.getId());
        Task inTrashed = newTask(ws, trashed, "zz-trashed", editor.getId());
        Task noProject = newTask(ws, null, "zz-noproject", editor.getId());

        String calendar = "/api/v1/workspaces/" + ws.getId() + "/calendar/tasks";
        String analytics = "/api/v1/workspaces/" + ws.getId() + "/production-analytics?periodId=all";
        String list = "/api/v1/workspaces/" + ws.getId() + "/tasks?size=100";
        String filtered = list + "&kinds=MEDIA";
        Set<String> all = Set.of(inLive.getId(), inTrashed.getId(), noProject.getId());
        assertEquals(all, ids(admin, list));
        assertEquals(all, ids(admin, filtered));
        assertEquals(all, calendarIds(owner, calendar));
        assertEquals(3, analyticsTasks(owner, analytics));

        trashed.setStatus("SOFT_DELETED");
        trashed.setDeletedAt(LocalDateTime.now());
        trashed.setHardDeleteAfter(LocalDateTime.now().plusDays(30));
        clientRepository.save(trashed);

        Set<String> withoutTrashed = Set.of(inLive.getId(), noProject.getId());
        assertEquals(withoutTrashed, ids(admin, list));
        assertEquals(withoutTrashed, ids(admin, filtered));
        assertEquals(withoutTrashed, ids(editor, list));
        assertEquals(withoutTrashed, searched(ws, null));
        assertEquals(withoutTrashed, searched(ws, editor));
        assertEquals(withoutTrashed, calendarIds(owner, calendar));
        assertEquals(2, analyticsTasks(owner, analytics));

        trashed.setStatus("ACTIVE");
        trashed.setDeletedAt(null);
        trashed.setHardDeleteAfter(null);
        clientRepository.save(trashed);
        assertEquals(all, ids(admin, list));
        assertEquals(all, searched(ws, null));
        assertEquals(all, calendarIds(owner, calendar));
        assertEquals(3, analyticsTasks(owner, analytics));
    }

    /** The title search the MCP uses (admin: whole workspace; editor: their own tasks). */
    private Set<String> searched(Workspace ws, User editor) {
        var page = editor == null
                ? taskRepository.searchByTitle(ws.getId(), "%zz-%", org.springframework.data.domain.Pageable.unpaged())
                : taskRepository.searchByTitleForAssignee(ws.getId(), editor.getId(), "%zz-%",
                        org.springframework.data.domain.Pageable.unpaged());
        return page.stream().map(Task::getId).collect(java.util.stream.Collectors.toSet());
    }

    private Set<String> calendarIds(User caller, String url) throws Exception {
        String res = mockMvc.perform(get(url).header("Authorization", bearer(caller)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(res, "$.data.items[*].id");
        return Set.copyOf(ids);
    }

    private int analyticsTasks(User caller, String url) throws Exception {
        String res = mockMvc.perform(get(url).header("Authorization", bearer(caller)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(res, "$.data.tasks");
    }

    private Set<String> ids(User caller, String url) throws Exception {
        String res = mockMvc.perform(get(url).header("Authorization", bearer(caller)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(res, "$.data.content[*].id");
        return Set.copyOf(ids);
    }

    private User newMember(Workspace ws, String tag, WorkspaceRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private Client newClient(Profile profile) {
        return clientRepository.save(Client.builder().name("tp_" + UUID.randomUUID().toString().substring(0, 8))
                .profileId(profile.getId()).status("ACTIVE").tier(ClientTier.standard)
                .inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Task newTask(Workspace ws, Client client, String title, String assigneeId) {
        return taskRepository.save(Task.builder()
                .title(title).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .clientId(client == null ? null : client.getId())
                .assigneeId(assigneeId).kind(TaskKind.MEDIA).deadline(LocalDateTime.now().plusDays(2))
                .status(TaskStatusCatalog.statusForAssignee(assigneeId))
                .isArchived(false).version(0).build());
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
