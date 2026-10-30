package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;
import xyz.hustlytasker.portal.repository.ClientTaskRequestRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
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

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * N79 (đợt rà SQL 2026-10-29) — accept/reject một yêu cầu của khách đọc trạng thái không khoá, nên hai lượt
 * song song cùng thấy NEW: hai accept tạo hai Task, accept + reject có thể để lại REJECTED mà Task vẫn được
 * tạo. Mỗi ca chạy vài vòng vì không có khoá thì thứ tự xen kẽ phụ thuộc lịch luồng. Ca tuần tự "reject rồi
 * accept vẫn duyệt được" (msg#34) đã có ở {@link ClientRequestInboxIntegrationTest#reject_thenAccept_stillSucceeds}.
 */
class ClientRequestAcceptRaceIntegrationTest extends AbstractIntegrationTest {

    private static final int ROUNDS = 4;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientTaskRequestRepository requestRepository;
    @Autowired private JdbcTemplate jdbc;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newAdmin(Workspace ws, String prefix) {
        User user = userRepository.save(User.builder().username(prefix + UUID.randomUUID())
                .email(prefix + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        return user;
    }

    private Workspace newWorkspace(String name) {
        Profile profile = profileRepository.save(Profile.builder().name(name + "Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder().name(name + "_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    private ClientTaskRequest newRequest(Workspace ws, String title) {
        return requestRepository.save(ClientTaskRequest.builder().profileId(ws.getProfileId()).workspaceId(ws.getId())
                .submittedVia("SHARE_LINK").title(title).status(ClientRequestStatus.NEW).build());
    }

    private int tasksTitled(Workspace ws, String title) {
        return jdbc.queryForObject("SELECT count(*) FROM \"Task\" WHERE \"workspaceId\" = ? AND title = ?",
                Integer.class, ws.getId(), title);
    }

    /** Chạy hai request cùng lúc sau một barrier, trả về [status, body] của từng lượt. */
    private List<String[]> race(MockHttpServletRequestBuilder a, MockHttpServletRequestBuilder b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            Future<String[]> fa = pool.submit(() -> {
                barrier.await();
                var r = mockMvc.perform(a).andReturn().getResponse();
                return new String[]{String.valueOf(r.getStatus()), r.getContentAsString()};
            });
            Future<String[]> fb = pool.submit(() -> {
                barrier.await();
                var r = mockMvc.perform(b).andReturn().getResponse();
                return new String[]{String.valueOf(r.getStatus()), r.getContentAsString()};
            });
            return List.of(fa.get(30, TimeUnit.SECONDS), fb.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
        }
    }

    private MockHttpServletRequestBuilder accept(Workspace ws, ClientTaskRequest request, User admin) {
        return post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                .with(csrf()).header("Authorization", bearerFor(admin));
    }

    private MockHttpServletRequestBuilder reject(Workspace ws, ClientTaskRequest request, User admin) {
        return post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/reject")
                .with(csrf()).header("Authorization", bearerFor(admin))
                .contentType("application/json").content("{\"note\":\"N79\"}");
    }

    @Test
    void twoConcurrentAccepts_createExactlyOneTask_loserGets1187() throws Exception {
        Workspace ws = newWorkspace("N79AcceptAccept");
        User adminA = newAdmin(ws, "n79_aa_a_");
        User adminB = newAdmin(ws, "n79_aa_b_");

        for (int round = 0; round < ROUNDS; round++) {
            String title = "N79 double accept " + round;
            ClientTaskRequest request = newRequest(ws, title);

            List<String[]> results = race(accept(ws, request, adminA), accept(ws, request, adminB));

            long ok = results.stream().filter(r -> r[0].equals("200")).count();
            assertEquals(1, ok, "vòng " + round + ": đúng một lượt accept thắng");
            String[] loser = results.stream().filter(r -> !r[0].equals("200")).findFirst().orElseThrow();
            assertEquals("409", loser[0], "vòng " + round + ": lượt thua nhận 409, body=" + loser[1]);
            assertTrue(loser[1].contains("1187"), "vòng " + round + ": lượt thua nhận mã 1187, body=" + loser[1]);
            assertEquals(1, tasksTitled(ws, title), "vòng " + round + ": đúng một Task");
            ClientTaskRequest persisted = requestRepository.findById(request.getId()).orElseThrow();
            assertEquals(ClientRequestStatus.ACCEPTED, persisted.getStatus());
            assertNotNull(persisted.getTaskId());
        }
    }

    @Test
    void concurrentAcceptAndReject_neverLeaveRejectedWithATask() throws Exception {
        Workspace ws = newWorkspace("N79AcceptReject");
        User adminA = newAdmin(ws, "n79_ar_a_");
        User adminB = newAdmin(ws, "n79_ar_b_");

        for (int round = 0; round < ROUNDS; round++) {
            String title = "N79 accept vs reject " + round;
            ClientTaskRequest request = newRequest(ws, title);

            List<String[]> results = race(accept(ws, request, adminA), reject(ws, request, adminB));

            ClientTaskRequest persisted = requestRepository.findById(request.getId()).orElseThrow();
            int tasks = tasksTitled(ws, title);
            if (persisted.getStatus() == ClientRequestStatus.ACCEPTED) {
                // reject trước rồi accept (msg#34), hoặc accept trước và reject nhận 1187.
                assertEquals(1, tasks, "vòng " + round + ": ACCEPTED phải có đúng một Task");
                assertNotNull(persisted.getTaskId());
                assertEquals("200", results.get(0)[0], "vòng " + round + ": accept thắng, body=" + results.get(0)[1]);
            } else {
                assertEquals(ClientRequestStatus.REJECTED, persisted.getStatus());
                assertEquals(0, tasks, "vòng " + round + ": REJECTED thì không được có Task");
                assertNull(persisted.getTaskId());
            }
            for (String[] r : results) {
                assertTrue(r[0].equals("200") || r[0].equals("409"), "vòng " + round + ": chỉ 200 hoặc 409, body=" + r[1]);
            }
        }
    }
}
