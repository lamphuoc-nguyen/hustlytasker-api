package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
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

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P6 Giai đoạn C — lane Profile: soft-delete + restore + trash-list ({@code Q-P6-1} = (a)).
 *
 * <h2>Vì sao {@code Clock} bị mock ở đây</h2>
 * Cổng 30 ngày của {@code restoreProfile} đọc bean {@code Clock} (D5), và {@code deleteProfile} ĐÓNG DẤU
 * {@code hardDeleteAfter} bằng cùng bean đó. Mock một chỗ là đủ cho cả hai nửa — đó chính là thứ
 * {@code P6-9} phải đi vá ở lane Client sau khi đã ship.
 *
 * <p>⚠️ <b>Luật rút ra từ {@code P6-12}, áp dụng nguyên văn trong file này:</b> trong một test class đã
 * có đồng hồ giả, MỌI giá trị thời gian được so với đồng hồ của service phải dẫn xuất từ {@link #NOW} —
 * không {@code LocalDateTime.now()} thật. Test biên của cửa sổ khôi phục ở đây <b>dịch chính đồng hồ</b>
 * chứ không {@code setHardDeleteAfter} thẳng lên entity, nên nó đi qua đúng con đường production đi.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ProfileTrashIntegrationTest {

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

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 4, 10, 0);

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private Clock clock;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private AuditLogRepository auditLogRepository;

    @BeforeEach
    void setUp() {
        fixClockAt(NOW);
    }

    /** {@code doReturn ... when(mock)}, không {@code when(mock.call())} — xem bẫy đã ghi ở F12. */
    private void fixClockAt(LocalDateTime moment) {
        Instant instant = moment.atZone(VN).toInstant();
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(VN).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
    }

    private User newUser(String prefix) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Profile newProfile(String name, User owner, ProfileRole role) {
        Profile profile = profileRepository.save(Profile.builder().name(name).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(owner.getId()).profileId(profile.getId()).role(role).build());
        return profile;
    }

    /**
     * C3 — mọi test xoá phải cho caller MỘT profile thứ hai, nếu không guard "profile cuối cùng" bắn
     * trước và test đo nhầm thứ. Profile phụ này cố ý là {@code USER}, không phải OWNER: guard đếm
     * "còn chỗ nào vào được", không đếm "còn chỗ nào sở hữu".
     */
    private void giveSpareProfile(User user) {
        newProfile("Spare_" + UUID.randomUUID(), user, ProfileRole.USER);
    }

    // ─────────────────────────────────────────────────────── C2 · soft-delete

    // C2 + C6 + C8: xoá xong thì biến khỏi bộ chuyển Profile và hiện trong thùng rác kèm hạn khôi phục.
    @Test
    void deleteProfile_asOwner_movesToTrashAndOutOfSwitcher() throws Exception {
        User owner = newUser("c2_owner");
        giveSpareProfile(owner);
        Profile profile = newProfile("C2Profile", owner, ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/profiles/me").header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id=='" + profile.getId() + "')]").isEmpty());

        mockMvc.perform(get("/api/v1/profiles/trash").header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(profile.getId()))
                .andExpect(jsonPath("$.data[0].status").value("SOFT_DELETED"))
                .andExpect(jsonPath("$.data[0].deletedAt").exists())
                .andExpect(jsonPath("$.data[0].hardDeleteAfter").exists());

        Profile stored = profileRepository.findById(profile.getId()).orElseThrow();
        assertEquals(NOW, stored.getDeletedAt());
        assertEquals(NOW.plusDays(30), stored.getHardDeleteAfter(),
                "hạn khôi phục phải đóng dấu bằng CHÍNH bean Clock (D5/P6-9)");
    }

    // C2: idempotent — xoá lần hai là no-op và KHÔNG reset cửa sổ 30 ngày.
    @Test
    void deleteProfile_twice_isIdempotentAndDoesNotResetWindow() throws Exception {
        User owner = newUser("c2_idem");
        giveSpareProfile(owner);
        Profile profile = newProfile("C2Idem", owner, ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        // Đồng hồ nhảy 5 ngày rồi xoá lại. Nếu lần hai ghi đè, hạn sẽ thành NOW+35d.
        fixClockAt(NOW.plusDays(5));
        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        Profile stored = profileRepository.findById(profile.getId()).orElseThrow();
        assertEquals(NOW.plusDays(30), stored.getHardDeleteAfter());
        assertEquals(NOW, stored.getDeletedAt());
    }

    // C3 ⚠️ — guard SUY RA, không có trên diagram: không xoá được profile cuối cùng của chính mình.
    @Test
    void deleteProfile_whenItIsTheCallersLastActiveProfile_isRejected() throws Exception {
        User owner = newUser("c3_last");
        Profile only = newProfile("C3Only", owner, ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + only.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1226));

        assertEquals(ProfileStatus.ACTIVE, profileRepository.findById(only.getId()).orElseThrow().getStatus());
    }

    // C3 — profile phụ đang nằm TRONG THÙNG RÁC không tính là "còn chỗ vào được".
    @Test
    void deleteProfile_whenTheOnlySpareProfileIsItselfTrashed_isRejected() throws Exception {
        User owner = newUser("c3_spare_trashed");
        Profile spare = newProfile("C3SpareTrashed", owner, ProfileRole.OWNER);
        Profile main = newProfile("C3Main", owner, ProfileRole.OWNER);

        // Xoá spare trước (lúc này còn 2 ACTIVE nên hợp lệ), rồi thử xoá nốt cái còn lại.
        mockMvc.perform(delete("/api/v1/profiles/" + spare.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/profiles/" + main.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1226));
    }

    // C2 — "chỉ OWNER": ADMIN của Profile cũng không xoá được.
    @Test
    void deleteProfile_asProfileAdmin_returnsForbidden() throws Exception {
        User admin = newUser("c2_admin");
        giveSpareProfile(admin);
        Profile profile = newProfile("C2AdminProfile", admin, ProfileRole.ADMIN);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(admin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));
    }

    // H2 (IDOR) — người ngoài xoá profile của người khác nhận ĐÚNG response như với một UUID bịa.
    @Test
    void deleteProfile_byOutsider_returnsSameGenericAsRandomUuid() throws Exception {
        User outsider = newUser("c2_outsider");
        User owner = newUser("c2_victim");
        giveSpareProfile(owner);
        Profile victim = newProfile("C2Victim", owner, ProfileRole.OWNER);

        var real = mockMvc.perform(delete("/api/v1/profiles/" + victim.getId())
                        .with(csrf()).header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden()).andReturn();
        var random = mockMvc.perform(delete("/api/v1/profiles/" + UUID.randomUUID())
                        .with(csrf()).header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden()).andReturn();

        assertEquals(real.getResponse().getContentAsString(), random.getResponse().getContentAsString());
        assertEquals(ProfileStatus.ACTIVE, profileRepository.findById(victim.getId()).orElseThrow().getStatus());
    }

    // ─────────────────────────────────────────── H9 · thùng rác Workspace đổi trục quyền (Q7)

    /**
     * H9 — chủ dự án chốt {@code Q7}/{@code P6-22} ngày 2026-09-05: <i>"chỉ có người tạo ra workspace"</i>.
     *
     * <p>Test ghim <b>cả hai chiều</b> của bất đối xứng cũ trong một ca, vì sửa một chiều mà quên chiều
     * kia thì `P6-22` chỉ đổi hình dạng chứ không biến mất:
     * <ul>
     *   <li>workspace OWNER <b>không</b> phải profile OWNER: trước đây xoá được mà không thấy — nay THẤY;</li>
     *   <li>profile OWNER <b>không</b> sở hữu workspace: trước đây thấy mà không khôi phục được — nay
     *       KHÔNG còn thấy, tức danh sách thôi hứa một thứ nút bấm không làm được.</li>
     * </ul>
     *
     * <p>⚠️ Schema không có cột "người tạo workspace" (kiểm 2026-09-05), nên "người tạo" ánh xạ sang
     * {@code WorkspaceMember} role {@code OWNER} — thứ {@code createWorkspace} tự cấp cho người tạo.
     */
    @Test
    void workspaceTrashNowFollowsWorkspaceOwnershipNotProfileOwnership() throws Exception {
        User profileOwner = newUser("h9_profile_owner");
        User workspaceOwner = newUser("h9_ws_owner");
        Profile profile = newProfile("H9Profile", profileOwner, ProfileRole.OWNER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(workspaceOwner.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        Workspace ws = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("H9Ws").profileId(profile.getId()).status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(NOW.minusDays(1)).hardDeleteAfter(NOW.minusDays(1).plusDays(30)).build());
        // Chỉ workspaceOwner là OWNER của workspace này; profileOwner KHÔNG phải thành viên.
        workspaceMemberRepository.saveAndFlush(WorkspaceMember.builder()
                .userId(workspaceOwner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());

        // Chiều 1: người xoá được nay THẤY nó.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(workspaceOwner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(ws.getId()));

        // Chiều 2: profile OWNER không sở hữu workspace thì KHÔNG còn thấy — danh sách thôi hứa thứ
        // `restoreWorkspace` (đòi WorkspaceRole.OWNER) sẽ từ chối.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(profileOwner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
    }

    /**
     * H9 — chỉ {@code OWNER} của workspace, không phải mọi thành viên.
     *
     * <p>{@code restoreWorkspace} đòi {@code WorkspaceRole.OWNER}, nên một {@code MEMBER}/{@code ADMIN}
     * thấy workspace trong thùng rác cũng không làm gì được với nó — đúng lỗi mà H9 đi sửa, chỉ ở mức role
     * thấp hơn.
     */
    @Test
    void workspaceTrashIsHiddenFromNonOwnerMembersOfThatWorkspace() throws Exception {
        User owner = newUser("h9_owner2");
        User admin = newUser("h9_admin");
        Profile profile = newProfile("H9Profile2", owner, ProfileRole.OWNER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());

        Workspace ws = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("H9Ws2").profileId(profile.getId()).status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(NOW.minusDays(1)).build());
        workspaceMemberRepository.saveAndFlush(WorkspaceMember.builder()
                .userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        workspaceMemberRepository.saveAndFlush(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    /** H9 — người ngoài Profile vẫn không dò được: guard CLIENT + gate C8 giữ nguyên tính chất chặn dò. */
    @Test
    void workspaceTrashStillRejectsSomeoneWithNoAccessToTheProfile() throws Exception {
        User owner = newUser("h9_owner3");
        Profile profile = newProfile("H9Profile3", owner, ProfileRole.OWNER);
        User outsider = newUser("h9_outsider");

        var real = mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden()).andReturn();
        var random = mockMvc.perform(get("/api/v1/profiles/" + UUID.randomUUID() + "/workspaces/trash")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden()).andReturn();

        assertEquals(real.getResponse().getContentAsString(), random.getResponse().getContentAsString());
    }

    // ─────────────────────────────────────────── C11 · cascade trạng thái xuống Workspace

    /**
     * C11 — chủ dự án chốt {@code Q4}/{@code P6-13} ngày 2026-09-05: <i>"xoá mềm profile thì đổi status
     * của workspace, không hiển thị"</i>.
     *
     * <p>Test này ghim <b>ba</b> thứ trong một, và thứ thứ ba mới là thứ dễ làm sai nhất:
     * <ol>
     *   <li>workspace {@code ACTIVE} → {@code SUSPENDED} và biến mất khỏi listing;</li>
     *   <li>workspace người dùng <b>tự tay</b> bỏ vào thùng rác ({@code SOFT_DELETED}) <b>không bị đụng
     *       tới</b> — giữ nguyên {@code deletedAt}/{@code hardDeleteAfter} của riêng nó;</li>
     *   <li>⚠️ <b>KHÔNG hàng nào bị hạ xuống {@code SOFT_DELETED}</b>. Đây là ranh giới an toàn dữ liệu:
     *       cron {@code hardDeleteExpiredWorkspaces} quét đúng status đó và <b>đang chạy thật</b> lúc
     *       03:00, nên nếu cascade dùng nhầm giá trị thì toàn bộ dữ liệu của một Profile mới bị xoá MỀM
     *       sẽ bị xoá VĨNH VIỄN sau 30 ngày — trong khi chính Profile ấy không có cron nào.</li>
     * </ol>
     */
    @Test
    void deletingAProfileSuspendsItsWorkspacesWithoutTouchingTheOnesAlreadyInTheTrash() throws Exception {
        User owner = newUser("c11_owner");
        giveSpareProfile(owner);
        Profile profile = newProfile("C11Profile", owner, ProfileRole.OWNER);

        Workspace live = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("C11Live").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        Workspace alreadyTrashed = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("C11Trashed").profileId(profile.getId()).status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(NOW.minusDays(3)).hardDeleteAfter(NOW.minusDays(3).plusDays(30)).build());

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        Workspace storedLive = workspaceRepository.findById(live.getId()).orElseThrow();
        assertEquals(WorkspaceStatus.SUSPENDED, storedLive.getStatus());
        assertNull(storedLive.getDeletedAt(), "SUSPENDED là ẩn, KHÔNG phải nằm trong thùng rác");
        assertNull(storedLive.getHardDeleteAfter(), "và vì thế không có hạn xoá cứng nào được đóng dấu");

        Workspace storedTrashed = workspaceRepository.findById(alreadyTrashed.getId()).orElseThrow();
        assertEquals(WorkspaceStatus.SOFT_DELETED, storedTrashed.getStatus(), "thùng rác của người dùng không bị đụng");
        assertEquals(NOW.minusDays(3), storedTrashed.getDeletedAt(), "cửa sổ 30 ngày riêng của nó giữ nguyên");

        // (3) — không hàng nào của profile này rơi vào tầm quét của cron hard-delete ngoài đúng cái
        // người dùng đã tự bỏ vào thùng rác từ trước.
        assertEquals(1, workspaceRepository.findByProfileIdAndStatus(
                        profile.getId(), WorkspaceStatus.SOFT_DELETED).size(),
                "cascade KHÔNG được dùng SOFT_DELETED — cron 03:00 quét đúng status đó và đang chạy thật");
    }

    /**
     * "Không hiển thị" phải đúng ở <b>mọi</b> đường đọc, không chỉ một.
     *
     * <p>Ba đường đi khác nhau, và chúng lọc theo ba điều kiện khác nhau — nên một cái đúng không suy ra
     * hai cái kia đúng: listing lọc {@code ACTIVE}, thùng rác workspace lọc {@code SOFT_DELETED},
     * landing tra {@code WorkspaceMember} join status. {@code SUSPENDED} phải rơi ra khỏi cả ba.
     */
    @Test
    void aSuspendedWorkspaceIsInvisibleOnEveryReadPath() throws Exception {
        User owner = newUser("c11_hidden");
        giveSpareProfile(owner);
        Profile profile = newProfile("C11Hidden", owner, ProfileRole.OWNER);
        Workspace ws = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("C11HiddenWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.saveAndFlush(WorkspaceMember.builder()
                .userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());

        // Trước khi xoá: landing trỏ đúng vào nó.
        mockMvc.perform(get("/api/v1/workspaces/landing?profileId=" + profile.getId())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceId").value(ws.getId()));

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        // Sau khi xoá: cả ba đường đọc cấp Profile trả 1227 (gate C8) — workspace không lọt ra ở đâu.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1227));
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1227));
        mockMvc.perform(get("/api/v1/workspaces/landing?profileId=" + profile.getId())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1227));

        // Và sau khi khôi phục Profile, landing tìm lại được nó — tức nó bị ẩn chứ không bị mất.
        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/workspaces/landing?profileId=" + profile.getId())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceId").value(ws.getId()));
    }

    /**
     * C11 — khôi phục Profile là <b>nghịch đảo chính xác</b>, không phải "hoàn tác mọi thứ".
     *
     * <p>Workspace bị ẩn theo Profile quay lại {@code ACTIVE}; workspace người dùng tự bỏ vào thùng rác
     * <b>ở lại</b> thùng rác. Đây chính là điều mà {@code P6-13} từng nói là schema thiếu một cột để
     * phân biệt — giá trị enum thứ ba cho không điều đó.
     */
    @Test
    void restoringAProfileResumesOnlyWhatItSuspended() throws Exception {
        User owner = newUser("c11_restore");
        giveSpareProfile(owner);
        Profile profile = newProfile("C11Restore", owner, ProfileRole.OWNER);
        Workspace resumed = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("C11Resumed").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        Workspace staysInTrash = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("C11Stays").profileId(profile.getId()).status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(NOW.minusDays(1)).hardDeleteAfter(NOW.minusDays(1).plusDays(30)).build());
        // H9 (2026-09-05): thùng rác Workspace nay theo quyền sở hữu WORKSPACE, nên owner phải thật sự là
        // WorkspaceMember(OWNER) mới thấy nó — trước H9 chỉ cần là Profile OWNER.
        workspaceMemberRepository.saveAndFlush(WorkspaceMember.builder()
                .userId(owner.getId()).workspaceId(staysInTrash.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        assertEquals(WorkspaceStatus.ACTIVE,
                workspaceRepository.findById(resumed.getId()).orElseThrow().getStatus());
        assertEquals(WorkspaceStatus.SOFT_DELETED,
                workspaceRepository.findById(staysInTrash.getId()).orElseThrow().getStatus(),
                "khôi phục Profile KHÔNG được kéo workspace mà người dùng tự bỏ vào thùng rác lên");

        // Và nó vẫn ở đúng chỗ người dùng mong đợi: thùng rác workspace.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(staysInTrash.getId()));
    }

    /**
     * C11 — không bỏ vào thùng rác được một workspace đang {@code SUSPENDED}.
     *
     * <p>Nếu cho phép, hàng đó rời khỏi tập {@code SUSPENDED} và `restoreProfile` sẽ không kéo nó lại:
     * một thao tác vô hình biến "tạm ẩn" thành "mất khi khôi phục Profile" — và nó lại rơi đúng vào tầm
     * quét của cron hard-delete.
     */
    @Test
    void aSuspendedWorkspaceCannotBeMovedToTheTrashByHand() throws Exception {
        User owner = newUser("c11_guard");
        giveSpareProfile(owner);
        Profile profile = newProfile("C11Guard", owner, ProfileRole.OWNER);
        Workspace ws = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("C11GuardWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.saveAndFlush(WorkspaceMember.builder()
                .userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));

        assertEquals(WorkspaceStatus.SUSPENDED,
                workspaceRepository.findById(ws.getId()).orElseThrow().getStatus());
    }

    // ─────────────────────────────────────────── C8 · profile trong thùng rác không dùng được

    // C8 — đây là mục dễ hở nhất: một rule enforced trên một path, để hở path kia (PROJECT_STATE §2.5).
    // Bốn đường vào khác nhau, hai đường qua verifyAccess và hai đường tự kiểm, cùng phải trả 1227.
    @Test
    void trashedProfile_isUnusableOnEveryEntryPoint() throws Exception {
        User owner = newUser("c8_owner");
        giveSpareProfile(owner);
        Profile profile = newProfile("C8Profile", owner, ProfileRole.OWNER);
        workspaceRepository.save(Workspace.builder().name("C8Ws").profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        // (1) selectProfile — chỗ quan trọng nhất: nếu hở, JWT mang activeProfileId của một tenant đã xoá.
        mockMvc.perform(post("/api/v1/profiles/select")
                        .with(csrf()).header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"profileId\":\"" + profile.getId() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1227));

        // (2) landing-workspace — request ngay sau selectProfile trong luồng thật.
        mockMvc.perform(get("/api/v1/workspaces/landing?profileId=" + profile.getId())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1227));

        // (3) liệt kê workspace của profile.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1227));

        // (4) TẠO dữ liệu mới trong một tenant đã xoá — đường qua ProfileAccessService.verifyAccess.
        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf()).header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"Thang 12/2026\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1227));
    }

    // C8 — thứ tự của gate: quyền TRƯỚC, status SAU. Người ngoài không được biết profile nào có thật
    // đang nằm trong thùng rác (đảo thứ tự sẽ biến 1227 thành một oracle dò profileId).
    @Test
    void trashedProfile_toAnOutsider_looksExactlyLikeNoAccess() throws Exception {
        User owner = newUser("c8_owner2");
        giveSpareProfile(owner);
        Profile profile = newProfile("C8Profile2", owner, ProfileRole.OWNER);
        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        User outsider = newUser("c8_outsider");
        var real = mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf()).header("Authorization", bearerFor(outsider))
                        .contentType("application/json").content("{\"name\":\"Nope\"}"))
                .andExpect(status().isForbidden()).andReturn();
        var random = mockMvc.perform(post("/api/v1/profiles/" + UUID.randomUUID() + "/workspaces")
                        .with(csrf()).header("Authorization", bearerFor(outsider))
                        .contentType("application/json").content("{\"name\":\"Nope\"}"))
                .andExpect(status().isForbidden()).andReturn();

        assertEquals(real.getResponse().getContentAsString(), random.getResponse().getContentAsString());
    }

    // ─────────────────────────────────────────────────────── C5 · restore

    @Test
    void restoreProfile_withinWindow_bringsItBackToTheSwitcher() throws Exception {
        User owner = newUser("c5_owner");
        giveSpareProfile(owner);
        Profile profile = newProfile("C5Profile", owner, ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        fixClockAt(NOW.plusDays(29));
        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(profile.getId()))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.role").value("OWNER"));

        Profile stored = profileRepository.findById(profile.getId()).orElseThrow();
        assertEquals(ProfileStatus.ACTIVE, stored.getStatus());
        assertNull(stored.getDeletedAt());
        assertNull(stored.getHardDeleteAfter());

        mockMvc.perform(get("/api/v1/profiles/trash").header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/v1/profiles/me").header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id=='" + profile.getId() + "')]").isNotEmpty());
    }

    // C5 — cổng 30 ngày. Test DỊCH ĐỒNG HỒ chứ không setHardDeleteAfter tay: cả hai nửa của cổng
    // (ghi hạn + đọc hạn) phải cùng đi qua bean Clock, đó là điều P6-9 đã trả giá để học.
    @Test
    void restoreProfile_pastRestoreWindow_isRejected() throws Exception {
        User owner = newUser("c5_expired");
        giveSpareProfile(owner);
        Profile profile = newProfile("C5Expired", owner, ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        fixClockAt(NOW.plusDays(31));
        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1225));

        assertEquals(ProfileStatus.SOFT_DELETED,
                profileRepository.findById(profile.getId()).orElseThrow().getStatus());
    }

    @Test
    void restoreProfile_whenNotInTrash_isRejected() throws Exception {
        User owner = newUser("c5_active");
        Profile profile = newProfile("C5Active", owner, ProfileRole.OWNER);

        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1224));
    }

    // C5 — "chỉ OWNER" áp cho cả đường ra, không chỉ đường vào.
    @Test
    void restoreProfile_asProfileAdmin_returnsForbidden() throws Exception {
        User owner = newUser("c5_r_owner");
        giveSpareProfile(owner);
        Profile profile = newProfile("C5RestoreGuard", owner, ProfileRole.OWNER);
        User admin = newUser("c5_r_admin");
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(admin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));
    }

    // ─────────────────────────────────────────────────────── C6 · trash list

    // C6 — thùng rác chỉ hiện với OWNER. Một ADMIN của cùng profile không thấy gì.
    @Test
    void getMyTrashedProfiles_showsNothingToANonOwnerMember() throws Exception {
        User owner = newUser("c6_owner");
        giveSpareProfile(owner);
        Profile profile = newProfile("C6Profile", owner, ProfileRole.OWNER);
        User admin = newUser("c6_admin");
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/profiles/trash").header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/v1/profiles/trash").header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(profile.getId()));
    }

    // C6 — `/trash` là segment tĩnh, KHÔNG được rơi vào route `/{profileId}/...` nào; và nó không rò rỉ
    // profile của người khác.
    @Test
    void getMyTrashedProfiles_neverLeaksAnotherUsersTrash() throws Exception {
        User owner = newUser("c6_leak_owner");
        giveSpareProfile(owner);
        Profile profile = newProfile("C6Leak", owner, ProfileRole.OWNER);
        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        User stranger = newUser("c6_stranger");
        mockMvc.perform(get("/api/v1/profiles/trash").header("Authorization", bearerFor(stranger)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
    }

    // ─────────────────────────────────────────────────────── C7 · audit

    // C7 — hai dòng AuditLog THẬT, trục profileId với workspaceId = null (V14 / P7 Q-P7-6).
    @Test
    void deleteAndRestore_eachWriteOneProfileScopedAuditRow() throws Exception {
        User owner = newUser("c7_owner");
        giveSpareProfile(owner);
        Profile profile = newProfile("C7Profile", owner, ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId())
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        List<AuditLog> rows = auditLogRepository.findAll().stream()
                .filter(r -> profile.getId().equals(r.getTargetId()))
                .toList();

        assertEquals(2, rows.size(), "đúng một dòng cho soft_deleted và một cho restored");
        assertTrue(rows.stream().anyMatch(r -> "profile.soft_deleted".equals(r.getAction())));
        assertTrue(rows.stream().anyMatch(r -> "profile.restored".equals(r.getAction())));
        for (AuditLog row : rows) {
            assertNull(row.getWorkspaceId(), "hành động cấp Profile không gắn với workspace nào");
            assertEquals(profile.getId(), row.getProfileId(), "trục tenant thứ hai — thứ V14 mở ra");
            assertEquals(owner.getId(), row.getActorUserId());
            assertEquals("Profile", row.getTargetType());
            assertNotNull(row.getCreatedAt());
        }
    }
}
