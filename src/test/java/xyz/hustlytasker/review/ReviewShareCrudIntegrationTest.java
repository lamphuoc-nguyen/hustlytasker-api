package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.repository.ShareLinkUnlockRepository;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RV Giai đoạn F — CRUD link {@code /r/} cho nhân viên (F1–F5) và {@code RV-9}: đổi/gỡ mật khẩu vô hiệu token mở khoá cũ.
 *
 * <p>Mọi khẳng định về mật khẩu/hạn/thu hồi đều đi qua gate KHÁCH thật ({@code /gate}, {@code /unlock}, {@code /content}) —
 * bài học F08-9: assert "hash khác raw" không chứng minh gì; chỉ có gate mở được bằng mật khẩu thô mới là bằng chứng.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewShareCrudIntegrationTest {

    private static final String SHARES = "/api/v1/review/shares";
    private static final String GUEST = "/api/v1/review/share/";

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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkUnlockRepository shareLinkUnlockRepository;
    @Autowired private TaskRepository taskRepository;

    // ================================================================================ F1 + gate khách

    @Test
    void createdLinkIsExactlyWhatTheGuestGateUnlockAndContentSee() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "A");
        ReviewAsset b = asset(s, "B");
        LocalDateTime expiresAt = LocalDateTime.now().plusDays(1).withNano(0);

        JsonNode created = dataOf(mockMvc.perform(staffJson(post(SHARES), s.staff(), Map.of(
                        "workspaceId", s.workspace().getId(),
                        "assetIds", List.of(b.getId(), a.getId(), b.getId()),
                        "name", "  Bản gửi khách  ",
                        "password", "  secret123  ",
                        "expiresAt", expiresAt.toString(),
                        "allowDownload", true)))
                .andExpect(status().isCreated())
                .andReturn());
        String slug = created.path("slug").asString();
        assertEquals("Bản gửi khách", created.path("name").asString());
        assertTrue(created.path("hasPassword").asBoolean());
        assertFalse(created.has("passwordHash"), "không bao giờ trả hash");
        assertTrue(created.path("url").asString().endsWith("/r/" + slug));
        assertTrue(created.path("taskId").isMissingNode() || created.path("taskId").isNull(), "link do team tạo: taskId null (ERD)");
        assertEquals(2, created.path("items").size(), "id trùng được gộp");
        assertEquals(b.getId(), created.path("items").get(0).path("assetId").asString());
        assertEquals("B", created.path("items").get(0).path("name").asString());
        assertEquals(a.getId(), created.path("items").get(1).path("assetId").asString());
        assertEquals(1, created.path("items").get(1).path("sortIndex").asInt());
        assertEquals(expiresAt, LocalDateTime.parse(created.path("expiresAt").asString()));
        assertEquals(s.staff().getId(), created.path("createdById").asString());

        // Gate khách: mật khẩu đã trim mở được; token thu được thấy đúng 2 asset theo thứ tự đã xếp.
        gate(slug, null).andExpect(jsonPath("$.data.status").value("PASSWORD_REQUIRED"));
        String token = unlock(slug, "secret123");
        gate(slug, token).andExpect(jsonPath("$.data.status").value("OK"))
                .andExpect(jsonPath("$.data.allowDownload").value(true));
        JsonNode content = dataOf(mockMvc.perform(guest(get(GUEST + slug + "/content")).header("X-Share-Unlock-Token", token))
                .andExpect(status().isOk()).andReturn());
        assertEquals(2, content.path("assets").size());
        assertEquals(b.getId(), content.path("assets").get(0).path("id").asString());
        assertEquals(a.getId(), content.path("assets").get(1).path("id").asString());
    }

    @Test
    void createRejectsForeignAssetsPastExpiryShortPasswordTooManyItemsAndOutsiders() throws Exception {
        Scene s = scene();
        Scene foreign = scene();
        ReviewAsset mine = asset(s, "mine");
        ReviewAsset theirs = asset(foreign, "theirs");

        create(s.staff(), s, List.of(mine.getId(), theirs.getId()), Map.of())
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1308));
        create(s.staff(), s, List.of(UUID.randomUUID().toString()), Map.of())
                .andExpect(jsonPath("$.code").value(1308));
        create(s.staff(), s, List.of(mine.getId()), Map.of("expiresAt", LocalDateTime.now().minusMinutes(1).toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1312));
        create(s.staff(), s, List.of(mine.getId()), Map.of("password", " abc "))
                .andExpect(jsonPath("$.code").value(1313));
        create(s.staff(), s, List.of(mine.getId()), Map.of("password", "x".repeat(73)))
                .andExpect(jsonPath("$.code").value(1313));
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tooMany.add(UUID.randomUUID().toString());
        }
        create(s.staff(), s, tooMany, Map.of()).andExpect(status().isBadRequest());
        create(s.staff(), s, List.of(), Map.of()).andExpect(status().isBadRequest());
        // Người ngoài workspace: cùng mã IDOR-generic của mọi đường vào theo workspaceId.
        create(foreign.staff(), s, List.of(mine.getId()), Map.of()).andExpect(jsonPath("$.code").value(1103));
        // Editor scope: an editor (MEMBER) of this very workspace is refused the same way — share links are an admin's.
        create(s.editor(), s, List.of(mine.getId()), Map.of())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));

        // Asset trong thùng rác không vào link được.
        ReviewAsset trashed = asset(s, "trashed");
        trashed.setDeletedAt(LocalDateTime.now());
        assetRepository.save(trashed);
        create(s.staff(), s, List.of(trashed.getId()), Map.of()).andExpect(jsonPath("$.code").value(1308));

        // Hợp lệ: mật khẩu rỗng = link mở.
        JsonNode open = dataOf(create(s.staff(), s, List.of(mine.getId()), Map.of("password", "   "))
                .andExpect(status().isCreated()).andReturn());
        assertFalse(open.path("hasPassword").asBoolean());
        gate(open.path("slug").asString(), null).andExpect(jsonPath("$.data.status").value("OK"));
    }

    // ================================================================================ F2

    @Test
    void listFiltersByStateAndAssetAndPaginatesByKeysetCursor() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "a");
        ReviewAsset b = asset(s, "b");
        String live = idOf(create(s.staff(), s, List.of(a.getId()), Map.of("name", "live")));
        String revoked = idOf(create(s.staff(), s, List.of(a.getId(), b.getId()), Map.of("name", "revoked")));
        String expired = idOf(create(s.admin(), s, List.of(b.getId()), Map.of("name", "expired")));
        ShareLink r = shareLinkRepository.findById(revoked).orElseThrow();
        r.setRevokedAt(LocalDateTime.now());
        shareLinkRepository.save(r);
        ShareLink e = shareLinkRepository.findById(expired).orElseThrow();
        e.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        shareLinkRepository.save(e);

        assertEquals(List.of(expired, revoked, live), ids(list(s.staff(), s, "")), "mới nhất trước, mọi admin thấy mọi link");
        assertEquals(List.of(live), ids(list(s.staff(), s, "&state=LIVE")));
        assertEquals(List.of(revoked), ids(list(s.staff(), s, "&state=REVOKED")));
        assertEquals(List.of(expired), ids(list(s.staff(), s, "&state=EXPIRED")));
        assertEquals(List.of(revoked, live), ids(list(s.staff(), s, "&assetId=" + a.getId())));
        assertEquals(List.of(revoked), ids(list(s.staff(), s, "&assetId=" + a.getId() + "&state=REVOKED")));
        JsonNode firstRow = list(s.staff(), s, "").path("items").get(0);
        assertTrue(firstRow.path("items").isMissingNode() || firstRow.path("items").isNull(), "danh sách không mang items");

        // Lật trang bằng cursor: 3 link, limit=1 ⇒ 3 trang, không trùng, không sót.
        List<String> seen = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 5 && (page == 0 || cursor != null); page++) {
            JsonNode data = list(s.staff(), s, "&limit=1" + (cursor == null ? "" : "&cursor=" + cursor));
            assertEquals(1, data.path("items").size());
            seen.add(data.path("items").get(0).path("id").asString());
            cursor = data.path("nextCursor").isNull() ? null : data.path("nextCursor").asString();
        }
        assertEquals(List.of(expired, revoked, live), seen);
        assertNull(cursor);

        mockMvc.perform(staff(get(SHARES + "?workspaceId=" + s.workspace().getId() + "&cursor=kh%C3%B4ng-ph%E1%BA%A3i-cursor"), s.staff()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1311));
        mockMvc.perform(staff(get(SHARES + "?workspaceId=" + s.workspace().getId() + "&state=BOGUS"), s.staff()))
                .andExpect(status().isBadRequest());
        Scene outsider = scene();
        mockMvc.perform(staff(get(SHARES + "?workspaceId=" + s.workspace().getId()), outsider.staff()))
                .andExpect(jsonPath("$.code").value(1103));
        // Editor scope: the share list is an admin's — an editor of the workspace gets the same denial.
        mockMvc.perform(staff(get(SHARES + "?workspaceId=" + s.workspace().getId()), s.editor()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
    }

    // ================================================================================ F3

    @Test
    void detailIsIdorGenericAndCarriesItems() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "a");
        String id = idOf(create(s.staff(), s, List.of(a.getId()), Map.of()));

        JsonNode detail = dataOf(mockMvc.perform(staff(get(SHARES + "/" + id), s.admin())).andExpect(status().isOk()).andReturn());
        assertEquals(1, detail.path("items").size());
        assertEquals("a", detail.path("items").get(0).path("name").asString());
        assertEquals(0, detail.path("viewCount").asInt());

        Scene foreign = scene();
        mockMvc.perform(staff(get(SHARES + "/" + id), foreign.admin()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1308));
        mockMvc.perform(staff(get(SHARES + "/" + UUID.randomUUID()), s.admin()))
                .andExpect(jsonPath("$.code").value(1308));
        // Editor scope: an editor of the same workspace can't open it either — same answer as a link that doesn't exist.
        mockMvc.perform(staff(get(SHARES + "/" + id), s.editor()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1308));
    }

    // ================================================================================ F4

    @Test
    void patchIsForCreatorOrAdminAndCasOnRowVersion() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "a");
        User otherMember = newUser("member");
        addMember(s.workspace(), otherMember, WorkspaceRole.MEMBER);
        JsonNode created = dataOf(create(s.staff(), s, List.of(a.getId()), Map.of()).andReturn());
        String id = created.path("id").asString();
        int v0 = created.path("rowVersion").asInt();

        // A MEMBER is refused: only admins write share links (spec v2 W1 fix — "the creator" no longer counts, see
        // ReviewTaskSyncOnReadyIntegrationTest.anEditorWhoMayNotSendNeverMintsExtendsOrReopensTheClientLink).
        patchLink(otherMember, id, Map.of("name", "trộm")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1309));
        Scene foreign = scene();
        patchLink(foreign.admin(), id, Map.of("name", "x")).andExpect(jsonPath("$.code").value(1308));

        JsonNode byAdmin = dataOf(patchLink(s.admin(), id, Map.of("name", "đổi bởi admin", "expectedRowVersion", v0, "showAllVersions", true))
                .andExpect(status().isOk()).andReturn());
        assertEquals("đổi bởi admin", byAdmin.path("name").asString());
        assertTrue(byAdmin.path("showAllVersions").asBoolean());
        assertTrue(byAdmin.path("allowComments").asBoolean(), "trường vắng giữ nguyên");
        assertEquals(v0 + 1, byAdmin.path("rowVersion").asInt());

        patchLink(s.staff(), id, Map.of("name", "cũ", "expectedRowVersion", v0))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1310));
        JsonNode byCreator = dataOf(patchLink(s.staff(), id, Map.of("allowComments", false)).andExpect(status().isOk()).andReturn());
        assertFalse(byCreator.path("allowComments").asBoolean());
        assertEquals("đổi bởi admin", byCreator.path("name").asString());
        assertEquals(v0 + 2, byCreator.path("rowVersion").asInt());
        patchLink(s.staff(), id, Map.of("expiresAt", LocalDateTime.now().minusDays(1).toString())).andExpect(jsonPath("$.code").value(1312));
    }

    @Test
    void changingOrClearingThePasswordKillsOldUnlockTokensAndExtendingRevivesAnExpiredLink() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "a");
        JsonNode created = dataOf(create(s.staff(), s, List.of(a.getId()), Map.of("password", "secret123")).andReturn());
        String id = created.path("id").asString();
        String slug = created.path("slug").asString();
        String oldToken = unlock(slug, "secret123");
        gate(slug, oldToken).andExpect(jsonPath("$.data.status").value("OK"));
        assertEquals(1, unlocksOf(id));

        // RV-9: đổi mật khẩu ⇒ token cũ chết, mật khẩu mới mở được, mật khẩu cũ không.
        JsonNode changed = dataOf(patchLink(s.staff(), id, Map.of("password", "newpass1")).andExpect(status().isOk()).andReturn());
        assertTrue(changed.path("hasPassword").asBoolean());
        assertEquals(0, unlocksOf(id));
        gate(slug, oldToken).andExpect(jsonPath("$.data.status").value("PASSWORD_REQUIRED"));
        mockMvc.perform(guest(post(GUEST + slug + "/unlock")).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "secret123"))))
                .andExpect(jsonPath("$.code").value(1162));
        String newToken = unlock(slug, "newpass1");
        gate(slug, newToken).andExpect(jsonPath("$.data.status").value("OK"));

        // Gỡ mật khẩu (password rỗng) ⇒ gate mở không cần token; token cũ cũng bị dọn.
        JsonNode cleared = dataOf(patchLink(s.staff(), id, Map.of("password", "")).andExpect(status().isOk()).andReturn());
        assertFalse(cleared.path("hasPassword").asBoolean());
        assertEquals(0, unlocksOf(id));
        gate(slug, null).andExpect(jsonPath("$.data.status").value("OK"));
        // Gỡ lần nữa: không đổi gì về mật khẩu ⇒ vẫn 200, không hạn chế.
        patchLink(s.staff(), id, Map.of("password", "  ")).andExpect(status().isOk());

        // Link hết hạn được gia hạn thì sống lại — không có trạng thái "đã hết hạn" nào lưu riêng.
        ShareLink expired = shareLinkRepository.findById(id).orElseThrow();
        expired.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        shareLinkRepository.save(expired);
        gate(slug, null).andExpect(jsonPath("$.data.status").value("EXPIRED"));
        JsonNode extended = dataOf(patchLink(s.staff(), id, Map.of("expiresAt", LocalDateTime.now().plusDays(2).toString()))
                .andExpect(status().isOk()).andReturn());
        assertFalse(extended.path("expiresAt").isNull());
        gate(slug, null).andExpect(jsonPath("$.data.status").value("OK"));
        JsonNode noExpiry = dataOf(patchLink(s.staff(), id, Map.of("clearExpiresAt", true, "expiresAt", LocalDateTime.now().plusDays(9).toString()))
                .andExpect(status().isOk()).andReturn());
        assertTrue(noExpiry.path("expiresAt").isNull(), "clearExpiresAt thắng khi gửi cả hai");
    }

    // ================================================================================ F5

    @Test
    void revokeIsAnIdempotentKillSwitchThatCanBeUndone() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "a");
        User otherMember = newUser("member");
        addMember(s.workspace(), otherMember, WorkspaceRole.MEMBER);
        JsonNode created = dataOf(create(s.staff(), s, List.of(a.getId()), Map.of()).andReturn());
        String id = created.path("id").asString();
        String slug = created.path("slug").asString();
        int v0 = created.path("rowVersion").asInt();
        gate(slug, null).andExpect(jsonPath("$.data.status").value("OK"));

        mockMvc.perform(staffJson(post(SHARES + "/" + id + "/revoke"), otherMember, Map.of()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1309));
        gate(slug, null).andExpect(jsonPath("$.data.status").value("OK"));

        JsonNode revoked = dataOf(mockMvc.perform(staff(post(SHARES + "/" + id + "/revoke"), s.admin()))
                .andExpect(status().isOk()).andReturn());
        assertFalse(revoked.path("revokedAt").isNull());
        assertEquals(v0 + 1, revoked.path("rowVersion").asInt());
        gate(slug, null).andExpect(jsonPath("$.data.status").value("UNAVAILABLE"));

        JsonNode again = dataOf(mockMvc.perform(staffJson(post(SHARES + "/" + id + "/revoke"), s.staff(), Map.of("revoked", true)))
                .andExpect(status().isOk()).andReturn());
        assertEquals(v0 + 1, again.path("rowVersion").asInt(), "bấm lặp: không bump");
        assertEquals(revoked.path("revokedAt").asString(), again.path("revokedAt").asString());

        JsonNode reopened = dataOf(mockMvc.perform(staffJson(post(SHARES + "/" + id + "/revoke"), s.staff(), Map.of("revoked", false)))
                .andExpect(status().isOk()).andReturn());
        assertTrue(reopened.path("revokedAt").isNull());
        assertEquals(v0 + 2, reopened.path("rowVersion").asInt());
        gate(slug, null).andExpect(jsonPath("$.data.status").value("OK"));
        assertEquals(List.of(id), ids(list(s.staff(), s, "&state=LIVE")));
        assertNotEquals(v0, reopened.path("rowVersion").asInt());
    }

    /**
     * Spec v2 R5 / §9.4 (W3 fix): a task's client link comes back only through Approve &amp; send. Un-revoking it here would
     * put the old slug in front of the client with whatever the head is now (a send without the chain), or a second live
     * link beside the one a later send made (every send of the task then failed); renaming it hid it from the send chain,
     * Copy link and T2, which find it by name. Both refused (1563); revoking it and its other settings stay the admin's.
     */
    @Test
    void aTasksClientLinkIsNeverUnrevokedOrRenamedHere() throws Exception {
        Scene s = scene();
        Task task = taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(s.workspace().getId())
                .profileId(s.workspace().getProfileId()).status(TaskStatusCatalog.REVIEW_A5).value(BigDecimal.ZERO)
                .isArchived(false).isPenalized(false).version(0).build());
        ShareLink link = shareLinkRepository.save(ShareLink.builder().slug("c-" + UUID.randomUUID())
                .workspaceId(s.workspace().getId()).taskId(task.getId()).name("CLIENT_BOARD")
                .createdById(s.admin().getId()).build());

        patchLink(s.admin(), link.getId(), Map.of("name", "renamed"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1563));
        patchLink(s.admin(), link.getId(), Map.of("name", "CLIENT_BOARD", "allowComments", false))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("CLIENT_BOARD"))
                .andExpect(jsonPath("$.data.allowComments").value(false));

        mockMvc.perform(staff(post(SHARES + "/" + link.getId() + "/revoke"), s.admin())).andExpect(status().isOk());
        mockMvc.perform(staffJson(post(SHARES + "/" + link.getId() + "/revoke"), s.admin(), Map.of("revoked", false)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1563));
        assertFalse(shareLinkRepository.findById(link.getId()).orElseThrow().getRevokedAt() == null, "still revoked");
        gate(link.getSlug(), null).andExpect(jsonPath("$.data.status").value("UNAVAILABLE"));
    }

    // ================================================================================ Helpers

    /**
     * Editor scope: share links are admin-only for an editor, so {@code staff} — who creates the links in these tests —
     * is a second workspace ADMIN; {@code editor} is a real MEMBER for the denials.
     */
    private record Scene(Workspace workspace, User admin, User staff, User editor) {
    }

    private Scene scene() {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        User staff = newUser("staff");
        addMember(workspace, staff, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        return new Scene(workspace, admin, staff, editor);
    }

    private ReviewAsset asset(Scene s, String name) {
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(s.workspace().getId()).name("f_" + UUID.randomUUID()).path("/").depth(0)
                .systemKey("root:" + UUID.randomUUID()).build());
        return assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(s.workspace().getId())
                .name(name).mediaKind(ReviewMediaKind.VIDEO).createdById(s.staff().getId()).build());
    }

    private org.springframework.test.web.servlet.ResultActions create(User caller, Scene s, List<String> assetIds,
                                                                      Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("workspaceId", s.workspace().getId());
        body.put("assetIds", assetIds);
        return mockMvc.perform(staffJson(post(SHARES), caller, body));
    }

    private org.springframework.test.web.servlet.ResultActions patchLink(User caller, String id, Map<String, Object> body) throws Exception {
        return mockMvc.perform(staffJson(patch(SHARES + "/" + id), caller, body));
    }

    private JsonNode list(User caller, Scene s, String query) throws Exception {
        return dataOf(mockMvc.perform(staff(get(SHARES + "?workspaceId=" + s.workspace().getId() + query), caller))
                .andExpect(status().isOk()).andReturn());
    }

    private static List<String> ids(JsonNode listData) {
        List<String> out = new ArrayList<>();
        listData.path("items").forEach(n -> out.add(n.path("id").asString()));
        return out;
    }

    private String idOf(org.springframework.test.web.servlet.ResultActions created) throws Exception {
        return dataOf(created.andExpect(status().isCreated()).andReturn()).path("id").asString();
    }

    private org.springframework.test.web.servlet.ResultActions gate(String slug, String unlockToken) throws Exception {
        MockHttpServletRequestBuilder req = guest(get(GUEST + slug + "/gate"));
        if (unlockToken != null) {
            req.header("X-Share-Unlock-Token", unlockToken);
        }
        return mockMvc.perform(req).andExpect(status().isOk());
    }

    private String unlock(String slug, String password) throws Exception {
        return dataOf(mockMvc.perform(guest(post(GUEST + slug + "/unlock")).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", password))))
                .andExpect(status().isOk()).andReturn()).path("unlockToken").asString();
    }

    private int unlocksOf(String shareId) {
        return (int) shareLinkUnlockRepository.findAll().stream().filter(u -> shareId.equals(u.getShareLinkId())).count();
    }

    /** Mỗi request khách một IP riêng: các limiter theo IP dùng chung một Redis cho cả file. */
    private static MockHttpServletRequestBuilder guest(MockHttpServletRequestBuilder builder) {
        return builder.with(csrf()).header("X-Forwarded-For", "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1));
    }

    private MockHttpServletRequestBuilder staff(MockHttpServletRequestBuilder builder, User user) {
        return builder.with(csrf()).header("Authorization", bearerFor(user));
    }

    private MockHttpServletRequestBuilder staffJson(MockHttpServletRequestBuilder builder, User user, Map<String, Object> body) {
        return staff(builder, user).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
    }

    private JsonNode dataOf(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
    }

    private void addMember(Workspace workspace, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(workspace.getId()).role(role).build());
    }
}
