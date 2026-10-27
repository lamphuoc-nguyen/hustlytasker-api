package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.support.TestAccess;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA S5 (BUG-S5-008) — who may CHANGE a task's money is the same question as who may SEE it: {@code VIEW_MONEY} over the
 * task's project (SPEC.md §2.1.3). Both money write paths are covered, {@code PATCH /tasks/{id}} and
 * {@code PATCH /tasks/{id}/pricing}, plus the bulk route that goes through the first.
 *
 * <p>Until this gate existed they asked for workspace ADMIN and the payroll locks only. A Supervisor with Money = Off
 * could open the Pricing popover on the project page and save an editor's reward over it — 800.000 đ became 850.000 đ
 * and the Owner saw the new figure after a refresh — while the Global View, which checks the permission in the UI,
 * refused the same edit. The server is the line that has to hold.
 */
class TaskMoneyEditPermissionIntegrationTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired TaskRepository taskRepository;

    @Test
    void aSupervisorWithoutMoneyCannotChangeAPriceOnEitherWritePath() throws Exception {
        Fixture f = fixture("money_perm_off");
        Task task = newTask(f);

        pricing(f.supervisor(), task, Map.of("editorAmount", 850000, "editorCurrency", "VND", "version", 0))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.VIEW_NOT_PERMITTED.getCode()));
        pricing(f.supervisor(), task, Map.of("clientPrice", 75, "clientCurrency", "USD", "version", 0))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.VIEW_NOT_PERMITTED.getCode()));
        editOne(f.supervisor(), task, Map.of("wageVND", 850000, "version", 0))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.VIEW_NOT_PERMITTED.getCode()));
        editBulk(f, f.supervisor(), Map.of("items", List.of(item(task, 0)), "wageVND", 850000))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(0))
                .andExpect(jsonPath("$.data.results[0].code").value(ErrorCode.VIEW_NOT_PERMITTED.getCode()));

        Task untouched = reload(task);
        assertEquals(0, new BigDecimal("800000").compareTo(untouched.getWageVND()), "the reward is unchanged");
        assertEquals(0, new BigDecimal("50").compareTo(untouched.getClientPrice()), "and so is the client's price");
        assertEquals(0, untouched.getVersion(), "nothing was written at all");
    }

    /** The rest of the task is still theirs to edit: the gate asks only when a money column actually changes. */
    @Test
    void aSupervisorWithoutMoneyStillEditsEverythingElse() throws Exception {
        Fixture f = fixture("money_perm_rest");
        Task task = newTask(f);

        editOne(f.supervisor(), task, Map.of("notesVi", "ghi chú", "version", 0)).andExpect(status().isOk());
        // The same figures sent back (the form carries the whole row) is not a money change.
        editOne(f.supervisor(), task, Map.of("wageVND", new BigDecimal("800000"), "version", 1))
                .andExpect(status().isOk());
    }

    @Test
    void theSamePersonWithMoneyOverThatProjectMayChangeIt() throws Exception {
        Fixture f = fixture("money_perm_on");
        Task task = newTask(f);
        TestAccess.grant(jdbc, f.ws().getId(), f.supervisor().getId(), "VIEW_MONEY");

        pricing(f.supervisor(), task, Map.of("editorAmount", 850000, "editorCurrency", "VND", "version", 0))
                .andExpect(status().isOk());
        assertEquals(0, new BigDecimal("850000").compareTo(reload(task).getWageVND()));
    }

    /** An Owner (agency OWNER ⇒ money over the whole board by role) is unaffected. */
    @Test
    void theOwnerMayChangeItAsBefore() throws Exception {
        Fixture f = fixture("money_perm_owner");
        Task task = newTask(f);

        pricing(f.owner(), task, Map.of("editorAmount", 850000, "editorCurrency", "VND", "version", 0))
                .andExpect(status().isOk());
        assertEquals(0, new BigDecimal("850000").compareTo(reload(task).getWageVND()));
    }

    // ---------------------------------------------------------------------------------------------------------------

    record Fixture(Profile profile, Workspace ws, Client project, User owner, User supervisor) {
    }

    /** Owner = board OWNER + agency OWNER (money by role). Supervisor = board ADMIN, agency USER, no grant: Money = Off. */
    private Fixture fixture(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
        Client project = clientRepository.save(Client.builder().name(tag + "_project_" + UUID.randomUUID())
                .profileId(profile.getId()).status("ACTIVE").tier(ClientTier.standard).inputQuality(3)
                .paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(java.time.LocalDateTime.now()).build());
        User owner = member(ws, tag + "_owner", WorkspaceRole.OWNER);
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId())
                .role(ProfileRole.OWNER).build());
        User supervisor = member(ws, tag + "_sup", WorkspaceRole.ADMIN);
        profileAccessRepository.save(ProfileAccess.builder().userId(supervisor.getId()).profileId(profile.getId())
                .role(ProfileRole.USER).build());
        return new Fixture(profile, ws, project, owner, supervisor);
    }

    private User member(Workspace ws, String tag, WorkspaceRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private Task newTask(Fixture f) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(f.ws().getId())
                .profileId(f.profile().getId()).clientId(f.project().getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .clientCurrency("USD").clientPrice(new BigDecimal("50")).jobPriceUSD(new BigDecimal("50"))
                .editorCurrency("VND").editorAmount(new BigDecimal("800000"))
                .value(new BigDecimal("800000")).wageVND(new BigDecimal("800000"))
                .exchangeRate(new BigDecimal("25300")).isArchived(false).version(0).build());
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private static Map<String, Object> item(Task task, int version) {
        return Map.of("taskId", task.getId(), "version", version);
    }

    private ResultActions pricing(User caller, Task task, Map<String, Object> body) throws Exception {
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/pricing").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions editOne(User caller, Task task, Map<String, Object> body) throws Exception {
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId()).with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions editBulk(Fixture f, User caller, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + f.ws().getId() + "/tasks/bulk/update").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
