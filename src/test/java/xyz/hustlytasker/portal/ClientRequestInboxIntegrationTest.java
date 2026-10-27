package xyz.hustlytasker.portal;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;
import xyz.hustlytasker.portal.repository.ClientTaskRequestRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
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

import xyz.hustlytasker.portal.util.PortalTextSanitizer;
import xyz.hustlytasker.task.util.TaskResourceFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F10 · Client request inbox, cụm 2 (msg#20-51) — Giai đoạn D. Bao phủ: list chỉ hiện NEW/REVIEWING
 * (msg#26), accept tạo Task thật qua {@code TaskService} (A1), reject không đụng Task, guard "đã
 * ACCEPTED" (không phải "đã REJECTED" — §1/§4), cạnh reject-rồi-accept vẫn hợp lệ, và IDOR hai lớp
 * (không phải thành viên workspace; đúng thành viên nhưng request thuộc workspace khác).
 */
class ClientRequestInboxIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientTaskRequestRepository requestRepository;
    @Autowired private TaskRepository taskRepository;

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> auditAppender;

    @BeforeEach
    void setUp() {
        auditLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        auditAppender = new ListAppender<>();
        auditAppender.start();
        auditLogger.addAppender(auditAppender);
    }

    @AfterEach
    void tearDown() {
        auditLogger.detachAppender(auditAppender);
    }

    private String auditLines() {
        return auditAppender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username)
                .email(username + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    private Workspace newActiveWorkspace(String name) {
        Profile profile = profileRepository.save(Profile.builder().name(name + "Profile").build());
        return workspaceRepository.save(Workspace.builder()
                .name(name).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE)
                .build());
    }

    private void addMember(Workspace workspace, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(workspace.getId()).role(role).build());
    }

    private ClientTaskRequest newRequest(Workspace workspace, ClientRequestStatus status, String title) {
        return requestRepository.save(ClientTaskRequest.builder()
                .profileId(workspace.getProfileId())
                .workspaceId(workspace.getId())
                .submittedVia("SHARE_LINK")
                .title(title)
                .status(status)
                .build());
    }

    // msg#26 — inbox chỉ hiện NEW/REVIEWING, ACCEPTED/REJECTED "ẩn khỏi inbox".
    @Test
    void list_asAdmin_returnsOnlyUnresolvedRequests() throws Exception {
        User admin = newUser("list_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("ListWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);

        newRequest(ws, ClientRequestStatus.NEW, "New one");
        newRequest(ws, ClientRequestStatus.REVIEWING, "Reviewing one");
        newRequest(ws, ClientRequestStatus.ACCEPTED, "Accepted one");
        newRequest(ws, ClientRequestStatus.REJECTED, "Rejected one");

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(2));
    }

    @Test
    void list_nonMember_isForbidden() throws Exception {
        User outsider = newUser("list_outsider_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("ListOutWs");

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden());
    }

    // ADMIN+ bắt buộc — MEMBER thường bị chặn giống hệt người ngoài (§1: cùng lời gọi F04/F05 B2).
    @Test
    void list_memberNotAdmin_isForbidden() throws Exception {
        User member = newUser("list_member_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("ListMemberWs");
        addMember(ws, member, WorkspaceRole.MEMBER);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden());
    }

    // A3.
    @Test
    void unreadCount_asAdmin_countsOnlyUnresolved() throws Exception {
        User admin = newUser("count_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("CountWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);

        newRequest(ws, ClientRequestStatus.NEW, "a");
        newRequest(ws, ClientRequestStatus.NEW, "b");
        newRequest(ws, ClientRequestStatus.ACCEPTED, "c");

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests/unread-count")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(2));
    }

    // msg#28-40, A1: accept tạo Task thật qua TaskService (assigneeId null, "Đang đợi giao"), và ghi
    // taskId/reviewedById/reviewedAt lên chính request.
    // Owner decision 2026-10-27 (rich-text audit #6): accept carries what the client wrote into the task — the notes
    // block keeps each field (still escaped, so a client's markup is shown as text, never run), a field holding one web
    // address fills the task link, and the escaped title is shown as the client typed it.
    @Test
    void accept_carriesTheRequestContentIntoTheTask() throws Exception {
        User admin = newUser("accept_content_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("AcceptContentWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);
        ClientTaskRequest request = requestRepository.save(ClientTaskRequest.builder()
                .profileId(ws.getProfileId())
                .workspaceId(ws.getId())
                .submittedVia("SHARE_LINK")
                .title(PortalTextSanitizer.sanitizeClientText("Q&A cut <30s>"))
                .notes(PortalTextSanitizer.sanitizeClientText("Font: Neometric\nWhite text <b>only</b>"))
                .script(PortalTextSanitizer.sanitizeClientText("https://docs.example.com/script?a=1&b=2"))
                .refs(PortalTextSanitizer.sanitizeClientText("See https://ref.example.com/v and the logo"))
                .rawFootage(PortalTextSanitizer.sanitizeClientText("https://drive.example.com/raw"))
                .status(ClientRequestStatus.NEW)
                .build());

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());

        Task task = taskRepository.findById(requestRepository.findById(request.getId()).orElseThrow().getTaskId()).orElseThrow();
        assertEquals("Q&A cut <30s>", task.getTitle());
        String notes = task.getNotesEn();
        assertTrue(notes.startsWith("<h2>From the client's request</h2><div><b>Notes</b></div>"), notes);
        assertTrue(notes.contains("<div>Font: Neometric</div><div>White text &lt;b&gt;only&lt;/b&gt;</div>"), notes);
        assertTrue(notes.contains("<a href=\"https://ref.example.com/v\">https://ref.example.com/v</a>"), notes);
        assertTrue(notes.contains("<div><b>Script</b></div>"), notes);
        assertEquals("https://drive.example.com/raw", TaskResourceFormat.parseResources(task.getResources()).linkRaw());
        TaskResourceFormat.ReferenceLinks refs = TaskResourceFormat.parseReferences(task.getReferences());
        assertEquals("https://docs.example.com/script?a=1&b=2", refs.scriptLink());
        assertEquals("", refs.referenceLink() == null ? "" : refs.referenceLink(), "a sentence is not a link");
    }

    // A request with only a title leaves the task's notes empty.
    @Test
    void accept_titleOnly_leavesNotesEmpty() throws Exception {
        User admin = newUser("accept_bare_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("AcceptBareWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);
        ClientTaskRequest request = newRequest(ws, ClientRequestStatus.NEW, "Just a title");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());

        Task task = taskRepository.findById(requestRepository.findById(request.getId()).orElseThrow().getTaskId()).orElseThrow();
        assertTrue(task.getNotesEn() == null || task.getNotesEn().isEmpty(), task.getNotesEn());
    }

    @Test
    void accept_asAdmin_createsTaskAndUpdatesRequest() throws Exception {
        User admin = newUser("accept_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("AcceptWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);
        ClientTaskRequest request = newRequest(ws, ClientRequestStatus.NEW, "Cần video quảng cáo");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.taskId").isNotEmpty());

        ClientTaskRequest persisted = requestRepository.findById(request.getId()).orElseThrow();
        assertEquals(ClientRequestStatus.ACCEPTED, persisted.getStatus());
        assertNotNull(persisted.getTaskId());
        assertEquals(admin.getId(), persisted.getReviewedById());
        assertNotNull(persisted.getReviewedAt());

        Task task = taskRepository.findById(persisted.getTaskId()).orElseThrow();
        assertEquals("Cần video quảng cáo", task.getTitle());
        assertNull(task.getAssigneeId());
        assertEquals("Đang đợi giao", task.getStatus());
        assertEquals(ws.getId(), task.getWorkspaceId());
        // QA VQ-16, catalogue [ADD-11] a: the admin who accepted the request is the task's Manager.
        assertEquals(admin.getId(), task.getManagerId());

        assertTrue(auditLines().contains("event=PORTAL_CLIENT_REQUEST_ACCEPTED"));
    }

    // msg#33 — guard chỉ chặn "đã ACCEPTED".
    @Test
    void accept_alreadyAccepted_returnsConflict() throws Exception {
        User admin = newUser("accept2_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("Accept2Ws");
        addMember(ws, admin, WorkspaceRole.ADMIN);
        ClientTaskRequest request = newRequest(ws, ClientRequestStatus.ACCEPTED, "Already done");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1187));
    }

    // msg#41-51: reject không chạm Task nào, set rejectionNote + reviewedById/reviewedAt (A6).
    @Test
    void reject_asAdmin_setsRejectionNoteWithoutCreatingTask() throws Exception {
        User admin = newUser("reject_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("RejectWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);
        ClientTaskRequest request = newRequest(ws, ClientRequestStatus.NEW, "Không phù hợp");

        long taskCountBefore = taskRepository.count();

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/reject")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"note\":\"Không đủ ngân sách\"}"))
                .andExpect(status().isOk());

        ClientTaskRequest persisted = requestRepository.findById(request.getId()).orElseThrow();
        assertEquals(ClientRequestStatus.REJECTED, persisted.getStatus());
        assertEquals("Không đủ ngân sách", persisted.getRejectionNote());
        assertEquals(admin.getId(), persisted.getReviewedById());
        assertNotNull(persisted.getReviewedAt());
        assertNull(persisted.getTaskId());
        assertEquals(taskCountBefore, taskRepository.count());

        assertTrue(auditLines().contains("event=PORTAL_CLIENT_REQUEST_REJECTED"));
    }

    // §4 finding: rejection is not terminal — reject rồi accept lại phải thành công.
    @Test
    void reject_thenAccept_stillSucceeds() throws Exception {
        User admin = newUser("cycle_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("CycleWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);
        ClientTaskRequest request = newRequest(ws, ClientRequestStatus.NEW, "Đổi ý sau");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/reject")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());
        assertEquals(ClientRequestStatus.REJECTED, requestRepository.findById(request.getId()).orElseThrow().getStatus());

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true));

        ClientTaskRequest finalState = requestRepository.findById(request.getId()).orElseThrow();
        assertEquals(ClientRequestStatus.ACCEPTED, finalState.getStatus());
        assertNotNull(finalState.getTaskId());
    }

    // BUG-S3B-012: a declined request must stay reachable (list ?status=REJECTED), keep its note, and not inflate the
    // pending count — the default inbox still hides it.
    @Test
    void list_statusRejected_returnsDeclinedOnlyAndKeepsNote() throws Exception {
        User admin = newUser("declined_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("DeclinedWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);
        newRequest(ws, ClientRequestStatus.NEW, "Still pending");
        newRequest(ws, ClientRequestStatus.ACCEPTED, "Accepted one");
        ClientTaskRequest declined = newRequest(ws, ClientRequestStatus.NEW, "Declined one");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + declined.getId() + "/reject")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"note\":\"Outside scope\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests")
                        .param("status", "REJECTED")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].id").value(declined.getId()))
                .andExpect(jsonPath("$.data.content[0].status").value("REJECTED"));

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + declined.getId())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rejectionNote").value("Outside scope"));

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].title").value("Still pending"));
        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests/unread-count")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(jsonPath("$.data").value(1));
    }

    @Test
    void list_statusRejected_doesNotLeakAcrossWorkspacesOrToNonAdmins() throws Exception {
        User admin = newUser("declined_idor_admin_" + UUID.randomUUID());
        User member = newUser("declined_idor_member_" + UUID.randomUUID());
        Workspace wsA = newActiveWorkspace("DeclinedIdorA");
        Workspace wsB = newActiveWorkspace("DeclinedIdorB");
        addMember(wsA, admin, WorkspaceRole.ADMIN);
        addMember(wsA, member, WorkspaceRole.MEMBER);
        newRequest(wsA, ClientRequestStatus.REJECTED, "Declined in A");
        newRequest(wsB, ClientRequestStatus.REJECTED, "Declined in B");

        mockMvc.perform(get("/api/v1/workspaces/" + wsA.getId() + "/client-requests")
                        .param("status", "REJECTED")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].title").value("Declined in A"));

        mockMvc.perform(get("/api/v1/workspaces/" + wsA.getId() + "/client-requests")
                        .param("status", "REJECTED")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/workspaces/" + wsB.getId() + "/client-requests")
                        .param("status", "REJECTED")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isForbidden());
    }

    // BUG-S3B-012: accepting a declined request creates exactly one task; repeating it is a 409 and creates nothing.
    @Test
    void acceptDeclined_createsOneTask_andRepeatCreatesNone() throws Exception {
        User admin = newUser("repeat_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("RepeatWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);
        ClientTaskRequest request = newRequest(ws, ClientRequestStatus.REJECTED, "Second thoughts");
        long tasksBefore = taskRepository.count();

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1187));

        assertEquals(tasksBefore + 1, taskRepository.count());
        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/client-requests")
                        .param("status", "REJECTED")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(jsonPath("$.data.content.length()").value(0));
    }

    // IDOR lớp 2: admin đúng của workspace A, nhưng requestId thuộc workspace B — 404 đồng nhất, không
    // phải "workspace admin thấy được mọi request bất kể workspaceId thật của nó".
    @Test
    void accept_requestBelongsToDifferentWorkspace_returnsNotFound() throws Exception {
        User admin = newUser("idor_admin_" + UUID.randomUUID());
        Workspace wsA = newActiveWorkspace("IdorWsA");
        Workspace wsB = newActiveWorkspace("IdorWsB");
        addMember(wsA, admin, WorkspaceRole.ADMIN);
        ClientTaskRequest requestInB = newRequest(wsB, ClientRequestStatus.NEW, "Thuộc workspace khác");

        mockMvc.perform(post("/api/v1/workspaces/" + wsA.getId() + "/client-requests/" + requestInB.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1186));
    }

    @Test
    void accept_randomRequestId_returnsNotFound() throws Exception {
        User admin = newUser("random_admin_" + UUID.randomUUID());
        Workspace ws = newActiveWorkspace("RandomWs");
        addMember(ws, admin, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + UUID.randomUUID() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1186));
    }

    // Cùng lỗ hổng F04-8/F05 B2 áp ngược cho F10: workspace trong thùng rác không được nhận Task mới.
    @Test
    void accept_softDeletedWorkspace_isRejected() throws Exception {
        User owner = newUser("softdel_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("SoftDelProfile").build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("SoftDelWs").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .build());
        addMember(ws, owner, WorkspaceRole.OWNER);
        ClientTaskRequest request = newRequest(ws, ClientRequestStatus.NEW, "Trong thùng rác");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/client-requests/" + request.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));
    }
}
