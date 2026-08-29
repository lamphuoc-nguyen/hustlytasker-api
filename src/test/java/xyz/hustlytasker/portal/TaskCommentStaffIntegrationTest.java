package xyz.hustlytasker.portal;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.task.entity.Task;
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

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F11 Giai đoạn D — nửa NHÂN VIÊN của tính năng bình luận cấp Task ({@link xyz.hustlytasker.portal.controller.TaskCommentController}).
 * Xem {@code F11_TASK_COMMENTS_CHECKLIST.md} cho quyết định đứng sau từng hành vi được assert dưới đây.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskCommentStaffIntegrationTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private ObjectMapper objectMapper;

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
        return newUser(username, UserRole.USER);
    }

    private User newUser(String username, UserRole role) {
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").displayName(username)
                .role(role).sessionVersion(0).build());
    }

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
    }

    private void addMember(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }

    private Task newTask(Workspace ws, String title) {
        return taskRepository.save(Task.builder()
                .title(title).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(0).build());
    }

    private record Fixture(Workspace ws, User owner, User editor) {
    }

    private Fixture newFixture() {
        Workspace ws = newWorkspace();
        User owner = newUser("owner_" + UUID.randomUUID());
        User editor = newUser("editor_" + UUID.randomUUID());
        addMember(ws, owner, WorkspaceRole.OWNER);
        addMember(ws, editor, WorkspaceRole.MEMBER);
        return new Fixture(ws, owner, editor);
    }

    // ---- Feed: cả hai visibility, cả comment lẫn audit event ----

    @Test
    void feedShowsBothInternalAndClientCommentsForStaff() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.ws(), "Feed task");

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("body", "ghi chú nội bộ", "visibility", "INTERNAL"))))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("body", "bình luận cho khách xem", "visibility", "CLIENT"))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/comments")
                        .header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].comment.visibility").value("INTERNAL"))
                .andExpect(jsonPath("$.data[1].comment.visibility").value("CLIENT"))
                .andExpect(jsonPath("$.data[0].type").value("COMMENT"));

        assertTrue(auditLines().contains("event=TASK_COMMENT_ADDED"), auditLines());
    }

    @Test
    void anEmptyCommentAfterSanitizeIsRejected() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.ws(), "Empty body task");

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("body", " ", "visibility", "INTERNAL"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1177));
    }

    /** A1's flagged risk: nothing writes AuditLog yet, but the read path must merge it in correctly the day
     * something does — seed one row directly and confirm it lands in the feed alongside a comment. */
    @Test
    void feedMergesAnAuditLogEventAlongsideComments() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.ws(), "Audit merge task");

        auditLogRepository.save(AuditLog.builder()
                .workspaceId(f.ws().getId()).actorUserId(f.owner().getId())
                .action("task.assigned").targetType("Task").targetId(task.getId())
                .createdAt(LocalDateTime.now().minusMinutes(5))
                .build());

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("body", "sau khi giao việc", "visibility", "INTERNAL"))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/comments")
                        .header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].type").value("EVENT"))
                .andExpect(jsonPath("$.data[0].event.action").value("task.assigned"))
                .andExpect(jsonPath("$.data[1].type").value("COMMENT"));
    }

    @Test
    void feedWorksFineWhileAuditLogTableIsStillEmpty() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.ws(), "Empty audit task");

        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/comments")
                        .header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ---- Edit / delete permissions ----

    private String postComment(User author, Task task, String body, String visibility) throws Exception {
        String raw = mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(author))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("body", body, "visibility", visibility))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(raw).get("data").get("id").asText();
    }

    @Test
    void editingIsAuthorOnly() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.ws(), "Edit task");
        String commentId = postComment(f.editor(), task, "bản gốc", "INTERNAL");

        mockMvc.perform(patch("/api/v1/comments/" + commentId)
                        .with(csrf()).header("Authorization", bearerFor(f.owner()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("body", "owner sửa hộ"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1126));

        mockMvc.perform(patch("/api/v1/comments/" + commentId)
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("body", "bản đã sửa"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.body").value("bản đã sửa"))
                .andExpect(jsonPath("$.data.editedAt").exists());
    }

    @Test
    void deletingIsAuthorOrAdmin() throws Exception {
        Fixture f = newFixture();
        User bystander = newUser("bystander_" + UUID.randomUUID());
        addMember(f.ws(), bystander, WorkspaceRole.MEMBER);
        Task task = newTask(f.ws(), "Delete task");
        String commentId = postComment(f.editor(), task, "xoá tôi đi", "INTERNAL");

        mockMvc.perform(delete("/api/v1/comments/" + commentId)
                        .with(csrf()).header("Authorization", bearerFor(bystander)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1126));

        // Admin (OWNER) không phải tác giả nhưng vẫn xoá được.
        mockMvc.perform(delete("/api/v1/comments/" + commentId)
                        .with(csrf()).header("Authorization", bearerFor(f.owner())))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/comments")
                        .header("Authorization", bearerFor(f.editor())))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ---- Reactions: hai NHÂN VIÊN khác nhau cùng một emoji không được đâm vào nhau ----

    @Test
    void twoDifferentStaffReactingWithTheSameEmojiDoNotCollide() throws Exception {
        Fixture f = newFixture();
        User other = newUser("reactor_" + UUID.randomUUID());
        addMember(f.ws(), other, WorkspaceRole.MEMBER);
        Task task = newTask(f.ws(), "Reaction task");
        String commentId = postComment(f.editor(), task, "react me", "INTERNAL");

        mockMvc.perform(post("/api/v1/comments/" + commentId + "/reactions")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json").content("{\"emoji\":\"👍\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reactions.['👍']").value(1));

        // Người thứ hai thả CÙNG emoji — trước bản vá, finder client-scoped sẽ ném
        // IncorrectResultSizeDataAccessException vì đã có 1 hàng viaShareLinkId=null cùng emoji.
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/reactions")
                        .with(csrf()).header("Authorization", bearerFor(other))
                        .contentType("application/json").content("{\"emoji\":\"👍\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reactions.['👍']").value(2));

        // editor gỡ reaction của chính mình — không đụng của other.
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/reactions")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json").content("{\"emoji\":\"👍\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reactions.['👍']").value(1));
    }

    // ---- Action-item lifecycle: §4 toàn bộ trạng thái ----

    @Test
    void actionItemLifecycle_assignResolveReopenReassignThenBothUnassignEdges() throws Exception {
        Fixture f = newFixture();
        User assigneeA = newUser("assigneeA_" + UUID.randomUUID());
        User assigneeB = newUser("assigneeB_" + UUID.randomUUID());
        addMember(f.ws(), assigneeA, WorkspaceRole.MEMBER);
        addMember(f.ws(), assigneeB, WorkspaceRole.MEMBER);
        Task task = newTask(f.ws(), "Lifecycle task");
        String commentId = postComment(f.editor(), task, "cần xử lý", "INTERNAL");

        // assign -> mở
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/assign")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("assigneeUserId", assigneeA.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actionAssignedToId").value(assigneeA.getId()))
                .andExpect(jsonPath("$.data.actionResolvedAt").doesNotExist());

        // resolve -> đã xử lý
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/resolve")
                        .with(csrf()).header("Authorization", bearerFor(assigneeA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actionResolvedById").value(assigneeA.getId()))
                .andExpect(jsonPath("$.data.actionResolvedAt").exists());

        // reopen -> mở lại (assignee giữ nguyên)
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/reopen")
                        .with(csrf()).header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actionResolvedAt").doesNotExist())
                .andExpect(jsonPath("$.data.actionAssignedToId").value(assigneeA.getId()));

        // reassign trong khi đang mở -> self-loop, assignee mới
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/assign")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("assigneeUserId", assigneeB.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actionAssignedToId").value(assigneeB.getId()))
                .andExpect(jsonPath("$.data.actionResolvedAt").doesNotExist());

        // unassign từ trạng thái MỞ -> bình luận sống, không có gì để clear thêm
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/assign")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content("{\"assigneeUserId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actionAssignedToId").doesNotExist())
                .andExpect(jsonPath("$.data.actionResolvedAt").doesNotExist());

        // Dựng lại action item rồi resolve, để test cạnh unassign-từ-đã-xử-lý.
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/assign")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("assigneeUserId", assigneeA.getId()))))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/resolve")
                        .with(csrf()).header("Authorization", bearerFor(assigneeA)))
                .andExpect(status().isOk());

        // unassign từ trạng thái ĐÃ XỬ LÝ -> cả 2 nhóm cột đều bị xoá cùng lúc.
        mockMvc.perform(post("/api/v1/comments/" + commentId + "/assign")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content("{\"assigneeUserId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actionAssignedToId").doesNotExist())
                .andExpect(jsonPath("$.data.actionResolvedAt").doesNotExist())
                .andExpect(jsonPath("$.data.actionResolvedById").doesNotExist());
    }

    @Test
    void assigningToANonMemberIsRejected() throws Exception {
        Fixture f = newFixture();
        User outsider = newUser("outsider_" + UUID.randomUUID());
        Task task = newTask(f.ws(), "Assignee invalid task");
        String commentId = postComment(f.editor(), task, "cần xử lý", "INTERNAL");

        mockMvc.perform(post("/api/v1/comments/" + commentId + "/assign")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("assigneeUserId", outsider.getId()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1190));
    }

    @Test
    void resolvingWithoutAnOpenActionItemIsRejected() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.ws(), "Resolve guard task");
        String commentId = postComment(f.editor(), task, "chưa giao việc", "INTERNAL");

        mockMvc.perform(post("/api/v1/comments/" + commentId + "/resolve")
                        .with(csrf()).header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1191));
    }

    @Test
    void reopeningWithoutAResolvedActionItemIsRejected() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.ws(), "Reopen guard task");
        String commentId = postComment(f.editor(), task, "chưa xử lý", "INTERNAL");

        mockMvc.perform(post("/api/v1/comments/" + commentId + "/reopen")
                        .with(csrf()).header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1192));
    }

    // ---- Mention notify: loại role=CLIENT (HT-026) ----

    @Test
    void mentionNotifyExcludesClientRoleWorkspaceMembers() throws Exception {
        Fixture f = newFixture();
        User staffTeammate = newUser("alice_" + UUID.randomUUID(), UserRole.USER);
        User clientRoleUser = newUser("bob_" + UUID.randomUUID(), UserRole.CLIENT);
        addMember(f.ws(), staffTeammate, WorkspaceRole.MEMBER);
        addMember(f.ws(), clientRoleUser, WorkspaceRole.MEMBER);
        Task task = newTask(f.ws(), "Mention task");

        mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "@" + staffTeammate.getUsername() + " và @" + clientRoleUser.getUsername() + " xem giúp",
                                "visibility", "INTERNAL"))))
                .andExpect(status().isOk());

        Set<String> mentioned = notificationRepository.findAll().stream()
                .filter(n -> NotificationType.TASK_COMMENT.equals(n.getType()))
                .filter(n -> f.editor().getId().equals(n.getActorId()))
                .map(Notification::getUserId)
                .collect(Collectors.toSet());

        assertEquals(Set.of(staffTeammate.getId()), mentioned,
                "chỉ thành viên role != CLIENT được nhắc; role CLIENT bị lọc bỏ (HT-026)");
    }

    // ---- Q3/F11-1: opt [visibility = INTERNAL] bọc msg#20-21 — ghim CẢ HAI chiều ----
    // Trước 2026-08-28 nhánh gác này không tồn tại và bộ test xanh với cả hai hành vi, nên sai lệch
    // so với diagram sống sót qua cả Giai đoạn C lẫn Giai đoạn D. Hai test dưới tồn tại để lần sau
    // ai đổi chiều thì phải đổi một test có tên nói rõ mình đang đổi cái gì.

    @Test
    void mentionInInternalCommentNotifies() throws Exception {
        Fixture f = newFixture();
        User staffTeammate = newUser("carol_" + UUID.randomUUID(), UserRole.USER);
        addMember(f.ws(), staffTeammate, WorkspaceRole.MEMBER);
        Task task = newTask(f.ws(), "Internal mention task");

        postComment(f.editor(), task, "@" + staffTeammate.getUsername() + " xem giúp", "INTERNAL");

        assertEquals(Set.of(staffTeammate.getId()), mentionRecipients(f.editor()),
                "bình luận INTERNAL có @mention thì người được nhắc PHẢI nhận thông báo");
    }

    @Test
    void mentionInClientVisibleCommentDoesNotNotify() throws Exception {
        Fixture f = newFixture();
        User staffTeammate = newUser("dave_" + UUID.randomUUID(), UserRole.USER);
        addMember(f.ws(), staffTeammate, WorkspaceRole.MEMBER);
        Task task = newTask(f.ws(), "Client-visible mention task");

        // Cùng một câu, cùng một người được nhắc — chỉ khác visibility.
        postComment(f.editor(), task, "@" + staffTeammate.getUsername() + " xem giúp", "CLIENT");

        assertEquals(Set.of(), mentionRecipients(f.editor()),
                "sequence bọc mention-notify trong opt [visibility = INTERNAL]: bình luận gửi KHÁCH "
                        + "không sinh thông báo nội bộ, kể cả khi có @mention (F11-1, Q3 chốt 2026-08-28)");
    }

    /** Tập userId đã nhận TASK_COMMENT do {@code actor} gây ra — dùng chung cho các test mention. */
    private Set<String> mentionRecipients(User actor) {
        return notificationRepository.findAll().stream()
                .filter(n -> NotificationType.TASK_COMMENT.equals(n.getType()))
                .filter(n -> actor.getId().equals(n.getActorId()))
                .map(Notification::getUserId)
                .collect(Collectors.toSet());
    }

    // ---- Mark read / unread counts, nhiều task lẫn nhiều user ----

    @Test
    void markReadAndUnreadCountsAcrossMultipleTasksAndUsers() throws Exception {
        Fixture f = newFixture();
        Task taskA = newTask(f.ws(), "Unread A");
        Task taskB = newTask(f.ws(), "Unread B");

        postComment(f.owner(), taskA, "bình luận A1", "INTERNAL");
        postComment(f.owner(), taskA, "bình luận A2", "INTERNAL");
        postComment(f.owner(), taskB, "bình luận B1", "INTERNAL");

        // editor chưa đọc gì cả — cả 2 task đều unread đầy đủ.
        mockMvc.perform(get("/api/v1/workspaces/" + f.ws().getId() + "/comments/unread-counts")
                        .header("Authorization", bearerFor(f.editor()))
                        .param("taskIds", taskA.getId(), taskB.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.['" + taskA.getId() + "']").value(2))
                .andExpect(jsonPath("$.data.['" + taskB.getId() + "']").value(1));

        mockMvc.perform(post("/api/v1/tasks/" + taskA.getId() + "/comments/read")
                        .with(csrf()).header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isOk());

        // Sau khi đọc task A: A về 0, B vẫn còn 1. owner (người viết, chưa gọi markRead) vẫn thấy đủ cả 2.
        mockMvc.perform(get("/api/v1/workspaces/" + f.ws().getId() + "/comments/unread-counts")
                        .header("Authorization", bearerFor(f.editor()))
                        .param("taskIds", taskA.getId(), taskB.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.['" + taskA.getId() + "']").value(0))
                .andExpect(jsonPath("$.data.['" + taskB.getId() + "']").value(1));

        mockMvc.perform(get("/api/v1/workspaces/" + f.ws().getId() + "/comments/unread-counts")
                        .header("Authorization", bearerFor(f.owner()))
                        .param("taskIds", taskA.getId(), taskB.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.['" + taskA.getId() + "']").value(2))
                .andExpect(jsonPath("$.data.['" + taskB.getId() + "']").value(1));
    }

    @Test
    void unreadCountsIgnoresTaskIdsFromAnotherWorkspaceInsteadOfLeaking() throws Exception {
        Fixture f = newFixture();
        Workspace otherWs = newWorkspace();
        Task foreignTask = newTask(otherWs, "Foreign workspace task");
        Task ownTask = newTask(f.ws(), "Own task");
        postComment(f.owner(), ownTask, "trong workspace của mình", "INTERNAL");

        mockMvc.perform(get("/api/v1/workspaces/" + f.ws().getId() + "/comments/unread-counts")
                        .header("Authorization", bearerFor(f.editor()))
                        .param("taskIds", ownTask.getId(), foreignTask.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.['" + ownTask.getId() + "']").value(1))
                .andExpect(jsonPath("$.data.['" + foreignTask.getId() + "']").doesNotExist());
    }

    // ---- Mention targets ----

    @Test
    void mentionTargetsExcludesClientRoleAndFiltersByQuery() throws Exception {
        Fixture f = newFixture();
        User alice = newUser("alice_search_" + UUID.randomUUID(), UserRole.USER);
        User clientRoleUser = newUser("bob_search_" + UUID.randomUUID(), UserRole.CLIENT);
        addMember(f.ws(), alice, WorkspaceRole.MEMBER);
        addMember(f.ws(), clientRoleUser, WorkspaceRole.MEMBER);
        Task task = newTask(f.ws(), "Mention target task");

        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/comments/mentions")
                        .header("Authorization", bearerFor(f.editor()))
                        .param("q", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(alice.getId()));
    }

    // ---- IDOR: uniform 404 cho task không thuộc quyền, và cho comment thuộc task đó ----

    @Test
    void feedForARandomOrForeignTaskIdReturnsTheUniformNotFound() throws Exception {
        Fixture f = newFixture();
        Workspace otherWs = newWorkspace();
        Task foreignTask = newTask(otherWs, "Foreign task");

        mockMvc.perform(get("/api/v1/tasks/" + UUID.randomUUID() + "/comments")
                        .header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));

        mockMvc.perform(get("/api/v1/tasks/" + foreignTask.getId() + "/comments")
                        .header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
    }

    @Test
    void editingACommentOnAForeignWorkspaceTaskReturnsTheUniformNotFound() throws Exception {
        Workspace foreignWs = newWorkspace();
        User foreignAuthor = newUser("foreign_author_" + UUID.randomUUID());
        addMember(foreignWs, foreignAuthor, WorkspaceRole.MEMBER);
        Task foreignTask = newTask(foreignWs, "Foreign task for comment");
        String foreignCommentId = postComment(foreignAuthor, foreignTask, "không liên quan đến bạn", "INTERNAL");

        Fixture f = newFixture();

        mockMvc.perform(patch("/api/v1/comments/" + foreignCommentId)
                        .with(csrf()).header("Authorization", bearerFor(f.editor()))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of("body", "cố sửa của người khác"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
    }

    @Test
    void actionOnARandomCommentIdReturnsPortalTaskCommentNotFound() throws Exception {
        Fixture f = newFixture();

        mockMvc.perform(post("/api/v1/comments/" + UUID.randomUUID() + "/resolve")
                        .with(csrf()).header("Authorization", bearerFor(f.editor())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1188));
    }
}
