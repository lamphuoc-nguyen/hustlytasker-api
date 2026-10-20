package xyz.hustlytasker.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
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
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * BE-SAL (owner decision D2, plan §9.1 item 6): the leaderboard ranks people by pay, so it is the one report where another
 * person's pay could leak through a sum or an order. An Editor sees only their own row; a Supervisor who is not an agency
 * admin and has no Money sees other people's rows without any figure (and ranked by task count), their own row with their own
 * pay — also when the Owner's call has just cached the full board.
 */
class LeaderboardPayLockdownIntegrationTest extends AbstractIntegrationTest {

    static final String A_DONE = "3456789";
    static final String A_PENDING = "1234567";
    static final String B_DONE = "7654322";
    static final String B_PENDING = "9876543";
    static final String SUP_PENDING = "4567891";
    // Board-wide sums (Completed, pending) and each person's tentative sum (Completed + pending): A, B.
    static final String[] TOTALS = {"11111111", "15679001"};
    static final String A_TENTATIVE = "4691356";
    static final String B_TENTATIVE = "17530865";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;

    private record Board(Workspace ws, User owner, User supervisor, User editorA, User editorB) {
    }

    @Test
    void anEditorSeesOnlyTheirOwnRow_withTheirOwnPay() throws Exception {
        Board b = board("lb_editor");
        MvcResult result = leaderboard(b, b.editorA());
        JsonNode rows = data(result);
        assertEquals(1, rows.size(), rows.toString());
        assertEquals(b.editorA().getId(), rows.get(0).get("userId").asString());
        assertAmount(A_DONE, rows.get(0).get("revenue"));
        assertAmount(A_PENDING, rows.get(0).get("pendingRevenue"));
        assertNoPay(body(result), B_DONE, B_PENDING, B_TENTATIVE, SUP_PENDING);
        assertNoPay(body(result), TOTALS);
    }

    @Test
    void aSupervisorWithoutMoney_seesOthersWithoutFigures_rankedByTaskCount_evenAfterTheOwnersCachedBoard() throws Exception {
        Board b = board("lb_sup");
        // Analytics over the whole board (a view, not money) — so the other people's rows are there to be masked.
        TestAccess.grant(jdbc, b.ws().getId(), b.supervisor().getId(), "VIEW_ANALYTICS");
        // The Owner's read caches the raw board first.
        JsonNode ownerRows = data(leaderboard(b, b.owner()));
        assertTrue(ownerRows.size() >= 3, ownerRows.toString());

        MvcResult result = leaderboard(b, b.supervisor());
        JsonNode rows = data(result);
        assertEquals(3, rows.size(), rows.toString());
        for (JsonNode row : rows) {
            if (b.supervisor().getId().equals(row.get("userId").asString())) {
                assertAmount(SUP_PENDING, row.get("pendingRevenue"));
            } else {
                assertTrue(row.get("revenue").isNull() && row.get("pendingRevenue").isNull()
                        && row.get("tentativeRevenue").isNull(), row.toString());
            }
        }
        // Ranked by task count (1, 1, 0), never by the hidden sums: the Supervisor (no Completed task) comes last.
        assertEquals(b.supervisor().getId(), rows.get(2).get("userId").asString());
        assertNoPay(body(result), A_DONE, A_PENDING, A_TENTATIVE, B_DONE, B_PENDING, B_TENTATIVE);
        assertNoPay(body(result), TOTALS);
    }

    @Test
    void aSupervisorWithTheRoleDefaults_seesOnlyTheirOwnRow() throws Exception {
        Board b = board("lb_sup_default");
        JsonNode rows = data(leaderboard(b, b.supervisor()));
        assertEquals(1, rows.size(), rows.toString());
        assertEquals(b.supervisor().getId(), rows.get(0).get("userId").asString());
    }

    // ============================================================================================== fixture

    private Board board(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User owner = member(profile, ws, tag + "_owner", WorkspaceRole.OWNER, ProfileRole.OWNER);
        User supervisor = member(profile, ws, tag + "_sup", WorkspaceRole.ADMIN, ProfileRole.USER);
        User editorA = member(profile, ws, tag + "_ea", WorkspaceRole.MEMBER, ProfileRole.USER);
        User editorB = member(profile, ws, tag + "_eb", WorkspaceRole.MEMBER, ProfileRole.USER);
        task(ws, editorA, TaskStatusCatalog.COMPLETED, A_DONE);
        task(ws, editorA, TaskStatusCatalog.IN_PROGRESS, A_PENDING);
        task(ws, editorB, TaskStatusCatalog.COMPLETED, B_DONE);
        task(ws, editorB, TaskStatusCatalog.IN_PROGRESS, B_PENDING);
        task(ws, supervisor, TaskStatusCatalog.IN_PROGRESS, SUP_PENDING);
        return new Board(ws, owner, supervisor, editorA, editorB);
    }

    /** Membership without any access grant: the role defaults apply. */
    private User member(Profile profile, Workspace ws, String tag, WorkspaceRole role, ProfileRole profileRole) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com").displayName(name)
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(profileRole)
                .build());
        return user;
    }

    private void task(Workspace ws, User assignee, String status, String pay) {
        taskRepository.save(Task.builder().title("Leaderboard " + UUID.randomUUID()).workspaceId(ws.getId())
                .profileId(ws.getProfileId()).assigneeId(assignee.getId()).status(status)
                .value(new BigDecimal(pay)).wageVND(new BigDecimal(pay)).isArchived(false).version(0).build());
    }

    private MvcResult leaderboard(Board b, User caller) throws Exception {
        return mockMvc.perform(get("/api/v1/workspaces/" + b.ws().getId() + "/leaderboard?periodId=all")
                .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(caller.getId(), caller.getRole().name(),
                        caller.getSessionVersion()))).andReturn();
    }

    private JsonNode data(MvcResult result) throws Exception {
        assertEquals(200, result.getResponse().getStatus(), body(result));
        return objectMapper.readTree(body(result)).get("data");
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()), expected + " vs " + node);
    }

    private static void assertNoPay(String body, String... amounts) {
        for (String amount : amounts) {
            assertFalse(body.contains(amount), "leaked " + amount + ": " + body);
            assertFalse(body.contains(String.format(Locale.ENGLISH, "%,d", Long.parseLong(amount))), "leaked " + amount);
        }
    }
}
