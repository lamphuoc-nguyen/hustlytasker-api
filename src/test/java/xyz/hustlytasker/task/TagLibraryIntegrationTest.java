package xyz.hustlytasker.task;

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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.task.entity.TagCategory;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TagCategoryRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskTagRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P8 Giai đoạn E — thư viện tag ({@code TagCategory}) + gán tag cho task ({@code TaskTag}).
 *
 * <h2>⚠️ File này gánh nhiều hơn bình thường</h2>
 * {@code TaskTag} nằm NGOÀI tầm {@code WorkspaceScopedRepositoryTest} ({@code P8-6}/{@code N16}) vì
 * nó không có trục tenant nào. Với mọi bảng khác, một query rò dữ liệu xuyên workspace bị lá chắn đó
 * bắt; ở đây <b>không có gì bắt hộ</b>, nên các test IDOR dưới đây là lớp bảo vệ duy nhất.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TagLibraryIntegrationTest {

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

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TagCategoryRepository tagCategoryRepository;
    @Autowired private TaskTagRepository taskTagRepository;
    @Autowired private TaskRepository taskRepository;

    private User newUser(String prefix) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** Workspace gắn vào một Profile — bắt buộc, vì `TagCategory.profileId` NOT NULL lấy từ đây. */
    private Workspace newWorkspace(User owner, WorkspaceRole role) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("W_" + UUID.randomUUID()).profileId(profile.getId()).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(owner.getId()).workspaceId(ws.getId()).role(role).build());
        return ws;
    }

    private void addMember(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }

    private Task newTask(Workspace ws) {
        return taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID()).workspaceId(ws.getId())
                .status(TaskStatusCatalog.ASSIGNED)
                .isArchived(false).isPenalized(false).version(0).build());
    }

    private String createTag(Workspace ws, User caller, String name) throws Exception {
        String body = mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(caller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return body.replaceAll(".*\"id\"\\s*:\\s*\"([^\"]+)\".*", "$1");
    }

    /** Tạo tag thẳng vào DB — dùng khi cần nhiều tag mà không muốn đi qua trần/guard. */
    private TagCategory seedTag(Workspace ws, User owner, String name) {
        return tagCategoryRepository.save(TagCategory.builder()
                .name(name).userId(owner.getId())
                .profileId(ws.getProfileId()).workspaceId(ws.getId()).build());
    }

    // ───────────────────────────────────────────── E7 · trần 15 và trùng tên

    /** E9 — tag thứ 16 bị chặn. Trần đếm theo TÀI KHOẢN (D5), không theo workspace. */
    @Test
    void createTag_beyondFifteenPerAccount_isRejected() throws Exception {
        User admin = newUser("e7_limit");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);

        for (int i = 0; i < 15; i++) {
            seedTag(ws, admin, "tag" + i);
        }

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"tag-thu-16\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1236))
                .andExpect(jsonPath("$.message").value("Đã đạt giới hạn 15 tags"));
    }

    /**
     * D5 — trần cộng dồn qua MỌI workspace, không phải 15 mỗi workspace. Đây là chỗ dễ "sửa cho hợp
     * lý" nhất trong Giai đoạn E, nên nó cần một test riêng ghim đúng hành vi hệ cũ.
     */
    @Test
    void createTag_limitIsPerAccount_notPerWorkspace() throws Exception {
        User admin = newUser("e7_cross");
        Workspace wsA = newWorkspace(admin, WorkspaceRole.ADMIN);
        Workspace wsB = newWorkspace(admin, WorkspaceRole.ADMIN);

        for (int i = 0; i < 15; i++) {
            seedTag(wsA, admin, "a" + i);
        }

        // Workspace B chưa có tag nào, nhưng tài khoản đã đủ 15 ⇒ vẫn bị chặn.
        mockMvc.perform(post("/api/v1/workspaces/" + wsB.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"tag-o-workspace-khac\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1236));
    }

    @Test
    void createTag_withDuplicateName_isRejectedCaseInsensitively() throws Exception {
        User admin = newUser("e7_dup");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        createTag(ws, admin, "Khan Cap");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"khan cap\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1237))
                .andExpect(jsonPath("$.message").value("Tag đã tồn tại"));
    }

    /**
     * Thứ tự guard: trần 15 kiểm TRƯỚC trùng tên ({@code tag-actions.ts:73-83}). Người đã đủ 15 tag
     * mà tạo trùng tên phải nhận thông điệp về GIỚI HẠN, không phải về trùng tên.
     */
    @Test
    void createTag_whenBothLimitAndDuplicateApply_reportsTheLimitFirst() throws Exception {
        User admin = newUser("e7_order");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        for (int i = 0; i < 15; i++) {
            seedTag(ws, admin, "t" + i);
        }

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"t0\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1236));
    }

    @Test
    void createTag_validatesNameEmptyAndLength() throws Exception {
        User admin = newUser("e7_name");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1238));

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + "x".repeat(31) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1239));
    }

    // ───────────────────────────────────────────── E6 · guard đọc vs ghi

    /**
     * {@code P8-14} — mục E6 ghi ADMIN cho cả bốn động từ, nhưng hệ cũ cho <b>MEMBER</b> đọc thư
     * viện tag ({@code tag-actions.ts:17}). Test này ghim rằng đường ĐỌC không bị siết.
     */
    @Test
    void getTags_isReadableByAPlainMember_notOnlyAdmin() throws Exception {
        User admin = newUser("e6_admin");
        User member = newUser("e6_member");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        addMember(ws, member, WorkspaceRole.MEMBER);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isOk());
    }

    @Test
    void createTag_asPlainMember_isForbidden() throws Exception {
        User admin = newUser("e6_c_admin");
        User member = newUser("e6_c_member");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        addMember(ws, member, WorkspaceRole.MEMBER);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"cua member\"}"))
                .andExpect(status().isForbidden());
    }

    /** Người ngoài workspace không đọc được thư viện tag. */
    @Test
    void getTags_asOutsider_isForbidden() throws Exception {
        User admin = newUser("e6_in");
        User outsider = newUser("e6_out");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden());
    }

    /** Thư viện tag là của TỪNG NGƯỜI: hai admin cùng workspace không thấy tag của nhau. */
    @Test
    void getTags_showsOnlyTheCallersOwnTags_notOtherMembersTags() throws Exception {
        User adminA = newUser("e6_a");
        User adminB = newUser("e6_b");
        Workspace ws = newWorkspace(adminA, WorkspaceRole.ADMIN);
        addMember(ws, adminB, WorkspaceRole.ADMIN);

        createTag(ws, adminA, "cua A");
        createTag(ws, adminB, "cua B");

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .header("Authorization", bearerFor(adminA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value("cua A"));
    }

    /** ADMIN của workspace vẫn KHÔNG sửa/xoá được tag của người khác ("defense-in-depth" hệ cũ). */
    @Test
    void updateAndDeleteTag_cannotTouchAnotherUsersTag_evenAsWorkspaceAdmin() throws Exception {
        User adminA = newUser("e6_own_a");
        User adminB = newUser("e6_own_b");
        Workspace ws = newWorkspace(adminA, WorkspaceRole.ADMIN);
        addMember(ws, adminB, WorkspaceRole.ADMIN);

        String tagOfA = createTag(ws, adminA, "rieng cua A");

        mockMvc.perform(patch("/api/v1/workspaces/" + ws.getId() + "/tags/" + tagOfA)
                        .with(csrf()).header("Authorization", bearerFor(adminB))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"bi doi\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/tags/" + tagOfA)
                        .with(csrf()).header("Authorization", bearerFor(adminB)))
                .andExpect(status().isForbidden());

        assertEquals("rieng cua A", tagCategoryRepository.findById(tagOfA).orElseThrow().getName());
    }

    /**
     * OC A5 (OPEN_ITEMS N47-8): guard chỉ so {@code userId} ⇒ tag của workspace B sửa/xoá được qua route của workspace A,
     * kể cả sau khi người đó đã rời B. Tag mang {@code workspaceId} NOT NULL — route phải khớp workspace của tag.
     */
    @Test
    void updateAndDeleteTag_throughAnotherWorkspacesRoute_isNotFound_evenForTheTagsOwner() throws Exception {
        User admin = newUser("oc_a5_owner");
        Workspace wsA = newWorkspace(admin, WorkspaceRole.ADMIN);
        Workspace wsB = newWorkspace(admin, WorkspaceRole.ADMIN);
        String tagOfB = createTag(wsB, admin, "cua B");
        workspaceMemberRepository.deleteAll(workspaceMemberRepository.findAll().stream()
                .filter(m -> m.getWorkspaceId().equals(wsB.getId()) && m.getUserId().equals(admin.getId())).toList());

        mockMvc.perform(patch("/api/v1/workspaces/" + wsA.getId() + "/tags/" + tagOfB)
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"doi qua A\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1240));
        mockMvc.perform(delete("/api/v1/workspaces/" + wsA.getId() + "/tags/" + tagOfB)
                        .with(csrf()).header("Authorization", bearerFor(admin)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1240));

        assertEquals("cua B", tagCategoryRepository.findById(tagOfB).orElseThrow().getName());
    }

    /** OC A5 — cùng lỗ ở đường gắn tag: tag của chính mình nhưng thuộc workspace khác không gắn được lên task của A. */
    @Test
    void setTaskTags_withTheCallersOwnTagFromAnotherWorkspace_isRejected() throws Exception {
        User admin = newUser("oc_a5_set");
        Workspace wsA = newWorkspace(admin, WorkspaceRole.ADMIN);
        Workspace wsB = newWorkspace(admin, WorkspaceRole.ADMIN);
        Task taskOfA = newTask(wsA);
        String tagOfB = createTag(wsB, admin, "tag B");

        mockMvc.perform(put("/api/v1/tasks/" + taskOfA.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + tagOfB + "\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1241));

        assertTrue(taskTagRepository.findByTaskId(taskOfA.getId()).isEmpty());
    }

    // ───────────────────────────────────────────── E8 · setTaskTags

    @Test
    void setTaskTags_replacesTheWholeSet_andGetReadsItBack() throws Exception {
        User admin = newUser("e8_set");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        Task task = newTask(ws);
        String t1 = createTag(ws, admin, "mot");
        String t2 = createTag(ws, admin, "hai");
        String t3 = createTag(ws, admin, "ba");

        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + t1 + "\",\"" + t2 + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        // THAY THẾ, không cộng dồn: t1/t2 biến mất, chỉ còn t3.
        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + t3 + "\"]}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/tags")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value("ba"));

        assertEquals(1, taskTagRepository.findByTaskId(task.getId()).size());
    }

    /** Danh sách rỗng = gỡ hết tag, và đó là thao tác hợp lệ chứ không phải lỗi. */
    @Test
    void setTaskTags_withEmptyList_clearsAllTags() throws Exception {
        User admin = newUser("e8_clear");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        Task task = newTask(ws);
        String t1 = createTag(ws, admin, "se bi go");

        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + t1 + "\"]}"))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

        assertTrue(taskTagRepository.findByTaskId(task.getId()).isEmpty());
    }

    /**
     * UNIQUE {@code (taskId, tagCategoryId)} — client gửi id lặp phải được khử, không phải làm cả
     * lượt ghi vỡ bằng lỗi ràng buộc.
     */
    @Test
    void setTaskTags_withDuplicateIdsInPayload_dedupesInsteadOfFailing() throws Exception {
        User admin = newUser("e8_dup");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        Task task = newTask(ws);
        String t1 = createTag(ws, admin, "lap lai");

        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + t1 + "\",\"" + t1 + "\",\"" + t1 + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        assertEquals(1, taskTagRepository.findByTaskId(task.getId()).size());
    }

    /**
     * Giữ một tag cũ + thêm một tag mới trong cùng lượt. Đây là ca mà thứ tự DELETE/INSERT quan
     * trọng: nếu INSERT chạy trước DELETE (Hibernate có quyền sắp xếp lại trong một transaction),
     * nó đụng UNIQUE với chính hàng đang tồn tại và cả lượt vỡ.
     */
    @Test
    void setTaskTags_keepingOneAndAddingAnother_doesNotHitTheUniqueConstraint() throws Exception {
        User admin = newUser("e8_order");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        Task task = newTask(ws);
        String t1 = createTag(ws, admin, "giu lai");
        String t2 = createTag(ws, admin, "them moi");

        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + t1 + "\"]}"))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + t1 + "\",\"" + t2 + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        assertEquals(2, taskTagRepository.findByTaskId(task.getId()).size());
    }

    // ───────────────────────────────────────────── E9 · IDOR

    /**
     * E9 — gán tag của workspace/người khác vào task của mình phải bị chặn. Đây là test mà
     * {@code WorkspaceScopedRepositoryTest} KHÔNG thay thế được: {@code TaskTag} không có trục
     * tenant nên lá chắn đó không soi nó ({@code P8-6}).
     */
    @Test
    void setTaskTags_withAnotherUsersTag_isRejected() throws Exception {
        User adminA = newUser("e9_a");
        User adminB = newUser("e9_b");
        Workspace wsA = newWorkspace(adminA, WorkspaceRole.ADMIN);
        Workspace wsB = newWorkspace(adminB, WorkspaceRole.ADMIN);

        Task taskOfA = newTask(wsA);
        String tagOfB = createTag(wsB, adminB, "cua B");

        mockMvc.perform(put("/api/v1/tasks/" + taskOfA.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(adminA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + tagOfB + "\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1241));

        assertTrue(taskTagRepository.findByTaskId(taskOfA.getId()).isEmpty());
    }

    /**
     * Hệ cũ đã phải VÁ đúng chỗ này ("AUDIT R1 — HIGH fix #19"): trước đó chỉ kiểm có session, nên
     * bất kỳ ai đăng nhập cũng đọc được tag của bất kỳ task nào chỉ bằng cách đoán id. Bản port
     * phải bắt đầu từ trạng thái đã vá — test ghim chính điều đó.
     */
    @Test
    void getTaskTags_fromAnotherWorkspace_isRejected() throws Exception {
        User adminA = newUser("e9_read_a");
        User outsider = newUser("e9_read_out");
        Workspace wsA = newWorkspace(adminA, WorkspaceRole.ADMIN);
        Task taskOfA = newTask(wsA);
        String tag = createTag(wsA, adminA, "bi mat");

        mockMvc.perform(put("/api/v1/tasks/" + taskOfA.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(adminA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + tag + "\"]}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tasks/" + taskOfA.getId() + "/tags")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden());
    }

    @Test
    void setTaskTags_asPlainMember_isForbidden() throws Exception {
        User admin = newUser("e9_set_admin");
        User member = newUser("e9_set_member");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        addMember(ws, member, WorkspaceRole.MEMBER);
        Task task = newTask(ws);

        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"tagCategoryIds\":[]}"))
                .andExpect(status().isForbidden());
    }

    // ───────────────────────────────────────────── cascade

    /**
     * FK {@code ON DELETE CASCADE} ({@code V1:4558}) — xoá tag thì mọi {@code TaskTag} của nó biến
     * mất theo. Ghim bằng test chứ không tin vào chữ "cascade": bài học {@code P6-2} là cùng một từ
     * trên diagram có thể là SET NULL, RESTRICT hay CASCADE tuỳ FK, ba kết cục khác hẳn nhau.
     */
    @Test
    void deleteTag_cascadesToTaskTagRows() throws Exception {
        User admin = newUser("e_cascade");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);
        Task task = newTask(ws);
        String tag = createTag(ws, admin, "se bi xoa");

        mockMvc.perform(put("/api/v1/tasks/" + task.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tagCategoryIds\":[\"" + tag + "\"]}"))
                .andExpect(status().isOk());
        assertEquals(1, taskTagRepository.findByTaskId(task.getId()).size());

        mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/tags/" + tag)
                        .with(csrf()).header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());

        assertTrue(taskTagRepository.findByTaskId(task.getId()).isEmpty(),
                "FK ON DELETE CASCADE phai don sach TaskTag");
        assertTrue(tagCategoryRepository.findById(tag).isEmpty());
    }

    @Test
    void tagEndpoints_requireAuthentication() throws Exception {
        User admin = newUser("e_anon");
        Workspace ws = newWorkspace(admin, WorkspaceRole.ADMIN);

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/tags"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }
}
