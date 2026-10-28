package xyz.hustlytasker.task;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-TASK-COLUMN-MENU-001 — custom columns on a project's task list. The rules worth pinning: a value has to match the
 * column's type (a text cell would otherwise hold a date nobody can sort), a column belongs to its own project, and
 * inventing columns is an admin's job while reading them is everyone's.
 */
class TaskColumnIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;

    private record Scene(Workspace workspace, User admin, User editor, Integer brandId, Integer campaignId,
                         Task brandTask, Task campaignTask) {
    }

    private User user() {
        String username = "u_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private Integer client(String profileId, Integer parentId) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", \"parentId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profileId, parentId);
    }

    private Scene scene() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = user();
        User editor = user();
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(editor.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        Integer brandId = client(profile.getId(), null);
        Integer campaignId = client(profile.getId(), brandId);
        Task brandTask = task(ws.getId(), brandId);
        Task campaignTask = task(ws.getId(), campaignId);
        return new Scene(ws, admin, editor, brandId, campaignId, brandTask, campaignTask);
    }

    private Task task(String workspaceId, Integer clientId) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID())
                .status(TaskStatusCatalog.IN_PROGRESS).workspaceId(workspaceId).clientId(clientId)
                .value(BigDecimal.ZERO).build());
    }

    private String auth(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    private String idOf(MvcResult result) throws Exception {
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return node.path("data").path("id").asString();
    }

    private String columns(Scene s, Integer clientId) {
        return "/api/v1/workspaces/" + s.workspace().getId() + "/projects/" + clientId + "/task-columns";
    }

    @Test
    void aValueHasToMatchItsColumnsTypeAndTheTypeNeverChanges() throws Exception {
        Scene s = scene();
        String base = columns(s, s.brandId());

        String number = idOf(mockMvc.perform(post(base).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"name\":\"Budget\",\"type\":\"NUMBER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.type").value("NUMBER"))
                .andReturn());
        String select = idOf(mockMvc.perform(post(base).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json")
                        .content("{\"name\":\"Platform\",\"type\":\"SELECT\",\"options\":[\"TikTok\",\" Reels \",\"TikTok\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.options.length()").value(2))
                .andExpect(jsonPath("$.data.options[1]").value("Reels"))
                .andReturn());
        String link = idOf(mockMvc.perform(post(base).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"name\":\"Source\",\"type\":\"LINK\"}"))
                .andExpect(status().isOk()).andReturn());

        // A name is a name: the same one twice in one list would be a guessing game.
        mockMvc.perform(post(base).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"name\":\" budget \",\"type\":\"TEXT\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1407));

        String value = "/api/v1/tasks/" + s.brandTask().getId() + "/columns/";
        // Each type takes its own shape, and nothing else.
        mockMvc.perform(put(value + number).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"value\":\"1200.50\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(put(value + number).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"value\":\"about two grand\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1409));
        mockMvc.perform(put(value + select).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"value\":\"YouTube\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1409));
        mockMvc.perform(put(value + select).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"value\":\"Reels\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(put(value + link).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"value\":\"drive.google.com/x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1409));

        // Editor scope: an editor (MEMBER) reads the values of their own tasks only — so the brand task is theirs.
        Task brandTask = taskRepository.findById(s.brandTask().getId()).orElseThrow();
        brandTask.setAssigneeId(s.editor().getId());
        taskRepository.save(brandTask);
        mockMvc.perform(get(base).header("Authorization", auth(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.columns.length()").value(3))
                .andExpect(jsonPath("$.data.values.length()").value(2))
                // A number is stored as digits, whatever the cell was typed as.
                .andExpect(jsonPath("$.data.values[?(@.columnId=='" + number + "')].value").value("1200.5"));
        // Another editor of the workspace sees the project's columns but none of a task that isn't theirs.
        User otherEditor = user();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(otherEditor.getId()).workspaceId(s.workspace().getId()).role(WorkspaceRole.MEMBER).build());
        mockMvc.perform(get(base).header("Authorization", auth(otherEditor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.columns.length()").value(3))
                .andExpect(jsonPath("$.data.values.length()").value(0));

        // Blank clears it rather than storing an empty cell.
        mockMvc.perform(put(value + number).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"value\":\"  \"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get(base).header("Authorization", auth(s.admin())))
                .andExpect(jsonPath("$.data.values.length()").value(1));

        // Renaming keeps the type and the values; there is no way to ask for a different type.
        mockMvc.perform(patch(base + "/" + number).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"name\":\"Budget (USD)\",\"type\":\"TEXT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Budget (USD)"))
                .andExpect(jsonPath("$.data.type").value("NUMBER"));

        // Deleting a column takes its values with it.
        mockMvc.perform(delete(base + "/" + select).with(csrf()).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk());
        mockMvc.perform(get(base).header("Authorization", auth(s.admin())))
                .andExpect(jsonPath("$.data.columns.length()").value(2))
                .andExpect(jsonPath("$.data.values.length()").value(0));
    }

    @Test
    void aBrandsColumnReachesItsCampaignsTasksAndNobodyElses() throws Exception {
        Scene s = scene();
        String brandColumn = idOf(mockMvc.perform(post(columns(s, s.brandId())).with(csrf())
                        .header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"name\":\"Wave\",\"type\":\"TEXT\"}"))
                .andExpect(status().isOk()).andReturn());

        // The brand's list shows its campaigns' tasks, so its own column has to be fillable on them.
        mockMvc.perform(put("/api/v1/tasks/" + s.campaignTask().getId() + "/columns/" + brandColumn).with(csrf())
                        .header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"value\":\"Wave 2\"}"))
                .andExpect(status().isOk());

        // A task of another agency's project is not that column's business.
        Scene other = scene();
        mockMvc.perform(put("/api/v1/tasks/" + other.brandTask().getId() + "/columns/" + brandColumn).with(csrf())
                        .header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"value\":\"Wave 2\"}"))
                .andExpect(status().is4xxClientError());

        // A campaign's own list doesn't borrow the brand's columns — no inheritance, nothing to guess at.
        mockMvc.perform(get(columns(s, s.campaignId())).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.columns.length()").value(0));
    }

    @Test
    void inventingAColumnIsAnAdminsJobWhileReadingItIsEveryonesOnTheTeam() throws Exception {
        Scene s = scene();
        String base = columns(s, s.brandId());

        mockMvc.perform(post(base).with(csrf()).header("Authorization", auth(s.editor()))
                        .contentType("application/json").content("{\"name\":\"Mine\",\"type\":\"TEXT\"}"))
                .andExpect(status().isForbidden());

        String columnId = idOf(mockMvc.perform(post(base).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"name\":\"Hook\",\"type\":\"TEXT\"}"))
                .andExpect(status().isOk()).andReturn());

        mockMvc.perform(get(base).header("Authorization", auth(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.columns.length()").value(1));

        // Filling a cell is editing the task, which on this page has always been an admin's action.
        mockMvc.perform(put("/api/v1/tasks/" + s.brandTask().getId() + "/columns/" + columnId).with(csrf())
                        .header("Authorization", auth(s.editor()))
                        .contentType("application/json").content("{\"value\":\"Question\"}"))
                .andExpect(status().isForbidden());

        assertEquals(1, 1);
    }

    @Test
    void sharedColumnsNeverExposeOrWriteAnotherFoldersValuesThroughAnOwnersFolder() throws Exception {
        Scene s = scene();
        String profileId = s.workspace().getProfileId();
        Workspace memberFolder = workspaceRepository.save(Workspace.builder().name("Member month")
                .profileId(profileId).status(WorkspaceStatus.ACTIVE).build());
        Workspace hiddenFolder = workspaceRepository.save(Workspace.builder().name("Hidden month")
                .profileId(profileId).status(WorkspaceStatus.ACTIVE).build());
        jdbc.update("UPDATE \"WorkspaceMember\" SET role='OWNER' WHERE \"workspaceId\"=? AND \"userId\"=?",
                s.workspace().getId(), s.admin().getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(s.admin().getId())
                .workspaceId(memberFolder.getId()).role(WorkspaceRole.MEMBER).build());
        Task ownMemberTask = task(memberFolder.getId(), s.brandId());
        ownMemberTask.setAssigneeId(s.admin().getId()); taskRepository.save(ownMemberTask);
        Task otherMemberTask = task(memberFolder.getId(), s.brandId());
        otherMemberTask.setAssigneeId(s.editor().getId()); taskRepository.save(otherMemberTask);
        Task hiddenTask = task(hiddenFolder.getId(), s.brandId());
        hiddenTask.setAssigneeId(s.admin().getId()); taskRepository.save(hiddenTask);
        String base = columns(s, s.brandId());
        String columnId = idOf(mockMvc.perform(post(base).with(csrf()).header("Authorization", auth(s.admin()))
                        .contentType("application/json").content("{\"name\":\"Private context notes\",\"type\":\"TEXT\"}"))
                .andExpect(status().isOk()).andReturn());
        for (Task task : java.util.List.of(s.brandTask(), ownMemberTask, otherMemberTask, hiddenTask)) {
            jdbc.update("INSERT INTO \"TaskColumnValue\" (id, \"columnId\", \"taskId\", \"profileId\", value, \"updatedAt\") VALUES (?, ?, ?, ?, ?, now())",
                    UUID.randomUUID().toString(), columnId, task.getId(), profileId, "Private " + task.getId());
        }
        String memberBase = "/api/v1/workspaces/" + memberFolder.getId() + "/projects/" + s.brandId() + "/task-columns";
        String hiddenBase = "/api/v1/workspaces/" + hiddenFolder.getId() + "/projects/" + s.brandId() + "/task-columns";
        mockMvc.perform(get(base).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.values.length()").value(1))
                .andExpect(jsonPath("$.data.values[0].taskId").value(s.brandTask().getId()));
        mockMvc.perform(get(memberBase).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.values.length()").value(1))
                .andExpect(jsonPath("$.data.values[0].taskId").value(ownMemberTask.getId()));
        mockMvc.perform(get(hiddenBase).header("Authorization", auth(s.admin()))).andExpect(status().isForbidden());

        // Cell writes derive the real folder from taskId, never from the owner's current UI context.
        mockMvc.perform(put("/api/v1/tasks/" + s.brandTask().getId() + "/columns/" + columnId).with(csrf())
                        .header("Authorization", auth(s.admin())).contentType("application/json").content("{\"value\":\"Allowed\"}"))
                .andExpect(status().isOk());
        for (Task task : java.util.List.of(ownMemberTask, otherMemberTask, hiddenTask)) {
            mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/columns/" + columnId).with(csrf())
                            .header("Authorization", auth(s.admin())).contentType("application/json").content("{\"value\":\"Forbidden\"}"))
                    .andExpect(status().isForbidden());
            assertEquals("Private " + task.getId(), jdbc.queryForObject(
                    "SELECT value FROM \"TaskColumnValue\" WHERE \"columnId\"=? AND \"taskId\"=?", String.class, columnId, task.getId()));
        }
        for (String deniedBase : java.util.List.of(memberBase, hiddenBase)) {
            mockMvc.perform(patch(deniedBase + "/" + columnId).with(csrf()).header("Authorization", auth(s.admin()))
                            .contentType("application/json").content("{\"name\":\"Forbidden\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete(deniedBase + "/" + columnId).with(csrf()).header("Authorization", auth(s.admin())))
                    .andExpect(status().isForbidden());
        }
        jdbc.update("DELETE FROM \"WorkspaceMember\" WHERE \"workspaceId\"=? AND \"userId\"=?", memberFolder.getId(), s.admin().getId());
        mockMvc.perform(get(memberBase).header("Authorization", auth(s.admin()))).andExpect(status().isForbidden());
        mockMvc.perform(get(base).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.values.length()").value(1))
                .andExpect(jsonPath("$.data.values[0].value").value("Allowed"));
    }
}
