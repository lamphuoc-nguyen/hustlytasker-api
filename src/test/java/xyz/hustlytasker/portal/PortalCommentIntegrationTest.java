package xyz.hustlytasker.portal;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.sharelink.ClientShareLinkAdminService;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F09 C5 — bình luận/reaction cấp Task trên portal. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalCommentIntegrationTest {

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
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ClientShareLinkAdminService linkAdmin;

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> auditAppender;

    @BeforeEach
    void setUpAuditCapture() {
        auditLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        auditAppender = new ListAppender<>();
        auditAppender.start();
        auditLogger.addAppender(auditAppender);
    }

    @AfterEach
    void tearDownAuditCapture() {
        auditLogger.detachAppender(auditAppender);
    }

    private String auditLines() {
        return auditAppender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
    }

    private static final String BASE = "/api/v1/portal/share/";

    /** Mỗi lời gọi một IP khác, không ngẫu nhiên — bốc trùng IP mà test rate limit đã đốt cạn là đỏ giả 429 (`OPEN_ITEMS` N37). */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_IP = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "203.0." + (113 + n / 250) + "." + (1 + n % 250);
    }

    private Integer newClient(String profileId) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profileId);
    }

    private String newLink(Integer clientId, String profileId) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profileId)
                .createdAt(LocalDateTime.now()).build());
        return raw;
    }

    private record Fixture(Profile profile, Workspace workspace, Integer client, String token, Task task) {
    }

    private Fixture newFixture() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        String token = newLink(client, profile.getId());
        Task task = taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID())
                .status(TaskStatusCatalog.REVIEW_A5)
                .workspaceId(ws.getId())
                .clientId(client)
                .build());
        return new Fixture(profile, ws, client, token, task);
    }

    @Test
    void postingACommentMakesItAppearInTheFeedWithAuthorTypeClient() throws Exception {
        Fixture f = newFixture();

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Khi nào có bản mới ạ?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authorType").value("CLIENT"))
                .andExpect(jsonPath("$.data.body").value("Khi nào có bản mới ạ?"));

        mockMvc.perform(get(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].authorType").value("CLIENT"));
    }

    @Test
    void anEmptyCommentAfterSanitizeIsRejected() throws Exception {
        Fixture f = newFixture();

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"\\u0000\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1177));
    }

    @Test
    void internalStaffCommentsNeverAppearInTheClientFeed() throws Exception {
        Fixture f = newFixture();
        jdbc.update("INSERT INTO \"TaskComment\" (id, \"taskId\", \"authorType\", visibility, body, "
                        + "\"isDeleted\", \"createdAt\") VALUES (?, ?, 'STAFF', 'INTERNAL', ?, false, now())",
                UUID.randomUUID().toString(), f.task().getId(), "ghi chú nội bộ, không cho khách xem");

        mockMvc.perform(get(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void postingACommentOnATaskOutsideScopeReturnsTheUniform404() throws Exception {
        Fixture f = newFixture();
        Integer otherClient = newClient(f.profile().getId());
        Task foreign = taskRepository.save(Task.builder()
                .title("Foreign").status(TaskStatusCatalog.REVIEW_A5)
                .workspaceId(f.workspace().getId()).clientId(otherClient).build());

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + foreign.getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"xin chào\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    /**
     * OC A4 (OPEN_ITEMS N47-4): đường nhân viên ({@code TaskCommentActionsServiceImpl.create}) kiểm {@code parentId}, đường
     * khách thì không — id rác va FK (500), còn comment INTERNAL hay comment của task khác thì được nhận làm cha.
     */
    @Test
    void aReplyOnlyHangsOffAVisibleLiveCommentOfTheSameTask() throws Exception {
        Fixture f = newFixture();
        Fixture other = newFixture();
        String internal = jdbc.queryForObject(
                "INSERT INTO \"TaskComment\" (id, \"taskId\", \"authorType\", visibility, body, "
                        + "\"isDeleted\", \"createdAt\") VALUES (?, ?, 'STAFF', 'INTERNAL', ?, false, now()) RETURNING id",
                String.class, UUID.randomUUID().toString(), f.task().getId(), "internal only");
        String foreignTask = jdbc.queryForObject(
                "INSERT INTO \"TaskComment\" (id, \"taskId\", \"authorType\", visibility, body, "
                        + "\"isDeleted\", \"createdAt\") VALUES (?, ?, 'CLIENT', 'CLIENT', ?, false, now()) RETURNING id",
                String.class, UUID.randomUUID().toString(), other.task().getId(), "task khác");
        String deleted = jdbc.queryForObject(
                "INSERT INTO \"TaskComment\" (id, \"taskId\", \"authorType\", visibility, body, "
                        + "\"isDeleted\", \"createdAt\") VALUES (?, ?, 'CLIENT', 'CLIENT', ?, true, now()) RETURNING id",
                String.class, UUID.randomUUID().toString(), f.task().getId(), "đã xoá");
        String visible = jdbc.queryForObject(
                "INSERT INTO \"TaskComment\" (id, \"taskId\", \"authorType\", visibility, body, "
                        + "\"isDeleted\", \"createdAt\") VALUES (?, ?, 'STAFF', 'CLIENT', ?, false, now()) RETURNING id",
                String.class, UUID.randomUUID().toString(), f.task().getId(), "gửi khách");

        for (String badParent : java.util.List.of(UUID.randomUUID().toString(), internal, foreignTask, deleted)) {
            mockMvc.perform(post(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                            .header("X-Forwarded-For", isolatedIp())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"trả lời\",\"parentId\":\"" + badParent + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(1189));
        }
        org.junit.jupiter.api.Assertions.assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM \"TaskComment\" WHERE \"taskId\" = ? AND \"authorType\" = 'CLIENT' AND body = 'trả lời'",
                Integer.class, f.task().getId()));

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"trả lời\",\"parentId\":\"" + visible + "\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void togglingAReactionAddsThenRemovesIt() throws Exception {
        Fixture f = newFixture();
        String commentId = jdbc.queryForObject(
                "INSERT INTO \"TaskComment\" (id, \"taskId\", \"authorType\", visibility, body, "
                        + "\"isDeleted\", \"createdAt\") VALUES (?, ?, 'CLIENT', 'CLIENT', ?, false, now()) RETURNING id",
                String.class, UUID.randomUUID().toString(), f.task().getId(), "great!");

        mockMvc.perform(post(BASE + f.token() + "/comments/" + commentId + "/reactions")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emoji\":\"👍\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(jsonPath("$.data[0].reactions.['👍']").value(1));

        // Phát hiện thiếu lúc dựng bảng rule×path Giai đoạn F: postComment (cùng service) ghi audit,
        // toggleReaction thì không — cùng hình dạng lỗi F04-12. `added=true` cho lượt thả đầu tiên.
        String afterAdd = auditLines();
        org.junit.jupiter.api.Assertions.assertTrue(afterAdd.contains("event=PORTAL_TASK_REACTION_TOGGLED"), afterAdd);
        org.junit.jupiter.api.Assertions.assertTrue(afterAdd.contains("added=true"), afterAdd);

        // Toggle lần 2 — gỡ.
        mockMvc.perform(post(BASE + f.token() + "/comments/" + commentId + "/reactions")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emoji\":\"👍\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(jsonPath("$.data[0].reactions.['👍']").doesNotExist());

        org.junit.jupiter.api.Assertions.assertTrue(auditLines().contains("added=false"), auditLines());
    }

    @Test
    void reactingToAnInternalCommentReturnsTheUniform404() throws Exception {
        Fixture f = newFixture();
        String commentId = jdbc.queryForObject(
                "INSERT INTO \"TaskComment\" (id, \"taskId\", \"authorType\", visibility, body, "
                        + "\"isDeleted\", \"createdAt\") VALUES (?, ?, 'STAFF', 'INTERNAL', ?, false, now()) RETURNING id",
                String.class, UUID.randomUUID().toString(), f.task().getId(), "internal only");

        mockMvc.perform(post(BASE + f.token() + "/comments/" + commentId + "/reactions")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emoji\":\"👍\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    /**
     * VX-D28: a Viewer link (a guest's here) reads the thread but can't post or react, and its snapshot says so;
     * switching it to Commenter lets the same link post.
     */
    @Test
    void aViewerLinkReadsCommentsButCannotPostUntilMadeCommenter() throws Exception {
        Fixture f = newFixture();
        ClientShareLinkAdminService.CreatedShareLink viewer = linkAdmin.createClientShareLink(f.client(),
                f.profile().getId(), null,
                new ClientShareLinkAdminService.LinkAccess(false, false, LocalDateTime.now().plusDays(7), "guest@example.com"));
        String comments = BASE + viewer.rawToken() + "/tasks/" + f.task().getId() + "/comments";

        mockMvc.perform(get(BASE + viewer.rawToken()).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.access.canComment").value(false))
                .andExpect(jsonPath("$.data.access.canApprove").value(false));
        mockMvc.perform(get(comments).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk());
        mockMvc.perform(post(comments).header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"Looks good\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1387));

        ClientShareLinkAdminService.ShareLinkView updated = linkAdmin.updateClientShareLinkAccess(viewer.view().id(),
                f.profile().getId(), new ClientShareLinkAdminService.LinkAccess(true, false, null, null), true, null);
        org.junit.jupiter.api.Assertions.assertEquals("guest@example.com", updated.guestEmail(),
                "changing the role never changes whose link it is");
        mockMvc.perform(post(comments).header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"Looks good\"}"))
                .andExpect(status().isOk());
    }

    // ---- Catalogue [ADD-11] b (QA VQ-16 review): a client's comment reaches the staff responsible for the task ------------

    @Autowired private xyz.hustlytasker.user.repository.UserRepository userRepository;
    @Autowired private xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private xyz.hustlytasker.notification.repository.NotificationRepository notificationRepository;

    private String staff(Workspace ws, String tag, xyz.hustlytasker.tenant.entity.WorkspaceRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        String id = userRepository.save(xyz.hustlytasker.user.entity.User.builder().username(name).email(name + "@example.com")
                .role(xyz.hustlytasker.user.entity.UserRole.USER).sessionVersion(0).emailVerified(true).build()).getId();
        workspaceMemberRepository.save(xyz.hustlytasker.tenant.entity.WorkspaceMember.builder()
                .userId(id).workspaceId(ws.getId()).role(role).build());
        return id;
    }

    /** Who got a TASK_COMMENT notice on this task, by user id. */
    private java.util.Map<String, xyz.hustlytasker.notification.entity.Notification> commentNotices(String taskId) {
        return notificationRepository.findAll().stream()
                .filter(n -> xyz.hustlytasker.notification.entity.NotificationType.TASK_COMMENT.equals(n.getType())
                        && taskId.equals(n.getTaskId()))
                .collect(java.util.stream.Collectors.toMap(
                        xyz.hustlytasker.notification.entity.Notification::getUserId, n -> n));
    }

    private void comment(Fixture f, String body) throws Exception {
        mockMvc.perform(post(BASE + f.token() + "/tasks/" + f.task().getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"" + body + "\"}"))
                .andExpect(status().isOk());
    }

    /** No Manager, no assigner: the editor and every active OWNER/ADMIN hear it — never nobody (legacy TSK-U13). */
    @Test
    void aClientCommentOnATaskWithNoManagerReachesTheEditorAndEveryAdmin() throws Exception {
        Fixture f = newFixture();
        String owner = staff(f.workspace(), "c_owner", xyz.hustlytasker.tenant.entity.WorkspaceRole.OWNER);
        String admin = staff(f.workspace(), "c_admin", xyz.hustlytasker.tenant.entity.WorkspaceRole.ADMIN);
        String editor = staff(f.workspace(), "c_editor", xyz.hustlytasker.tenant.entity.WorkspaceRole.MEMBER);
        String other = staff(f.workspace(), "c_member", xyz.hustlytasker.tenant.entity.WorkspaceRole.MEMBER);
        Task task = f.task();
        task.setAssigneeId(editor);
        taskRepository.save(task);

        comment(f, "Can the logo be bigger?");

        java.util.Map<String, xyz.hustlytasker.notification.entity.Notification> told = commentNotices(task.getId());
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of(editor, owner, admin), told.keySet(),
                "the editor and every admin — another member is not told");
        org.junit.jupiter.api.Assertions.assertFalse(told.containsKey(other));
        xyz.hustlytasker.notification.entity.Notification notice = told.get(admin);
        String client = jdbc.queryForObject("SELECT name FROM \"Client\" WHERE id = ?", String.class, f.client());
        org.junit.jupiter.api.Assertions.assertEquals(client + " left a comment", notice.getTitle());
        org.junit.jupiter.api.Assertions.assertEquals(client + " commented on \"" + task.getTitle()
                + "\" in the client portal: \"Can the logo be bigger?\"", notice.getBody());
        org.junit.jupiter.api.Assertions.assertNull(notice.getActorId(), "the client is not a staff user");
    }

    /** With a Manager: the editor and the Manager — not every admin. A reply says so. */
    @Test
    void aClientCommentOnATaskWithAManagerReachesTheManagerAndTheEditor() throws Exception {
        Fixture f = newFixture();
        String owner = staff(f.workspace(), "m_owner", xyz.hustlytasker.tenant.entity.WorkspaceRole.OWNER);
        String manager = staff(f.workspace(), "m_manager", xyz.hustlytasker.tenant.entity.WorkspaceRole.ADMIN);
        String editor = staff(f.workspace(), "m_editor", xyz.hustlytasker.tenant.entity.WorkspaceRole.MEMBER);
        Task task = f.task();
        task.setAssigneeId(editor);
        task.setManagerId(manager);
        task.setAssignedById(owner);
        taskRepository.save(task);
        String parent = jdbc.queryForObject(
                "INSERT INTO \"TaskComment\" (id, \"taskId\", \"authorType\", visibility, body, "
                        + "\"isDeleted\", \"createdAt\") VALUES (?, ?, 'STAFF', 'CLIENT', ?, false, now()) RETURNING id",
                String.class, UUID.randomUUID().toString(), task.getId(), "Here is v2");

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/comments")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Thanks, approved soon\",\"parentId\":\"" + parent + "\"}"))
                .andExpect(status().isOk());

        java.util.Map<String, xyz.hustlytasker.notification.entity.Notification> told = commentNotices(task.getId());
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of(editor, manager), told.keySet(),
                "the Manager comes before the assigner and the other admins");
        org.junit.jupiter.api.Assertions.assertTrue(told.get(manager).getTitle().endsWith(" replied to a comment"),
                told.get(manager).getTitle());
    }

    /** A long comment is cut to one short line in the notice; the thread keeps all of it. */
    @Test
    void aLongClientCommentIsShortenedInTheNotice() throws Exception {
        Fixture f = newFixture();
        String admin = staff(f.workspace(), "l_admin", xyz.hustlytasker.tenant.entity.WorkspaceRole.ADMIN);
        String longBody = "word ".repeat(80).trim();

        comment(f, longBody);

        String body = commentNotices(f.task().getId()).get(admin).getBody();
        org.junit.jupiter.api.Assertions.assertTrue(body.endsWith("…\""), body);
        org.junit.jupiter.api.Assertions.assertTrue(body.length() < longBody.length(), body);
    }
}
