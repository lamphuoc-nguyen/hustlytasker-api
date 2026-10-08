package xyz.hustlytasker.availability;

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
import xyz.hustlytasker.availability.entity.DailyAvailability;
import xyz.hustlytasker.availability.entity.ScheduleRule;
import xyz.hustlytasker.availability.repository.DailyAvailabilityRepository;
import xyz.hustlytasker.availability.repository.ScheduleExceptionRepository;
import xyz.hustlytasker.availability.repository.ScheduleRuleRepository;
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

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P1 Giai đoạn C — <b>đường GHI</b>, đo trên database thật.
 *
 * <h2>Vì sao class này phải tồn tại</h2>
 * Trước 2026-09-08, P1 <b>không có một test nào đi qua đường ghi</b>. Hai unit test duy nhất của nó
 * chỉ gọi hai hàm ĐỌC với repository đã mock. Hệ quả: cả ba lệnh ghi đặt
 * {@code setProfileId(userId) // fallback} vào một cột có FK {@code ON DELETE RESTRICT} sang
 * {@code Profile(id)} — tức <b>mọi lệnh ghi của P1 đều ném vi phạm khoá ngoại trên Postgres thật</b>
 * — và bộ test vẫn xanh, checklist vẫn đánh {@code [x]}. Một mock không có khoá ngoại.
 *
 * <p>Đây cũng là lý do {@code AvailabilityIdorIntegrationTest} (Giai đoạn D) phải seed thẳng qua
 * repository: lúc nó được viết, đường ghi còn hỏng. Sau lượt này thì không còn.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class AvailabilityWriteIntegrationTest {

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
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ScheduleRuleRepository scheduleRuleRepository;
    @Autowired private ScheduleExceptionRepository scheduleExceptionRepository;
    @Autowired private DailyAvailabilityRepository dailyAvailabilityRepository;

    private Workspace newWorkspace(String prefix) {
        Profile profile = profileRepository.save(
                Profile.builder().name(prefix + "_profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(prefix + "_ws_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
    }

    private User newMember(Workspace ws, String prefix) {
        User user = userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        return user;
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private String base(Workspace ws) {
        return "/api/v1/workspaces/" + ws.getId() + "/availability";
    }

    private String ruleBody(int dayOfWeek, String start, String end) {
        return "{\"dayOfWeek\":" + dayOfWeek + ",\"startTime\":\"" + start + "\",\"endTime\":\"" + end
                + "\",\"timezone\":\"Asia/Ho_Chi_Minh\",\"isActive\":true}";
    }

    // ---------------------------------------------------------------------------------
    // profileId — lỗi khiến toàn bộ nửa "ghi" của P1 chưa từng chạy được
    // ---------------------------------------------------------------------------------

    /**
     * ⚠️ Test này đỏ với <b>500</b> (vi phạm khoá ngoại) trên bản code trước lượt sửa. Nó không đo
     * gì tinh vi cả — chỉ là "lưu lịch của tôi rồi lưu được thật". Đó chính là điều đáng nói.
     */
    @Test
    void saveDailyAvailability_persistsTheRow_withProfileIdTakenFromTheWorkspace() throws Exception {
        Workspace ws = newWorkspace("write_daily");
        User member = newMember(ws, "member");
        LocalDate tomorrow = LocalDate.now().plusDays(1);

        mockMvc.perform(put(base(ws) + "/me/daily")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\":\"" + tomorrow + "T00:00:00\",\"schedule24slot\":{\"9\":\"BUSY\",\"10\":\"FREE\"}}"))
                .andExpect(status().isOk());

        List<DailyAvailability> rows = dailyAvailabilityRepository
                .findByWorkspaceIdAndUserIdAndDateBetween(ws.getId(), member.getId(),
                        tomorrow.atStartOfDay(), tomorrow.atTime(23, 59));
        assertEquals(1, rows.size());
        // Mệnh đề thật: profileId là của WORKSPACE, không phải userId.
        assertEquals(ws.getProfileId(), rows.get(0).getProfileId());
        assertNotEquals(member.getId(), rows.get(0).getProfileId());
        assertEquals("BUSY", rows.get(0).getSchedule24slot().get("9"));
    }

    @Test
    void upsertScheduleRule_persistsTheRow_withProfileIdTakenFromTheWorkspace() throws Exception {
        Workspace ws = newWorkspace("write_rule");
        User member = newMember(ws, "member");

        mockMvc.perform(put(base(ws) + "/rules")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleBody(1, "09:00", "17:00")))
                .andExpect(status().isOk());

        List<ScheduleRule> rules = scheduleRuleRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId());
        assertEquals(1, rules.size());
        assertEquals(ws.getProfileId(), rules.get(0).getProfileId());
        assertNotEquals(member.getId(), rules.get(0).getProfileId());
    }

    /**
     * OC A6 (OPEN_ITEMS N47-9): trước bản vá chỉ {@code @NotBlank} ⇒ chuỗi rác được lưu, rồi nổ 500 ở {@code isAvailable}
     * mỗi lần ai đó giao việc cho người này. Chặn ngay lúc ghi bằng 400 có mã.
     */
    @Test
    void upsertScheduleRule_withAGarbageTimezoneOrTime_isRejectedAs400AndNothingIsSaved() throws Exception {
        Workspace ws = newWorkspace("write_rule_bad");
        User member = newMember(ws, "member");

        for (String body : List.of(
                "{\"dayOfWeek\":1,\"startTime\":\"09:00\",\"endTime\":\"17:00\",\"timezone\":\"xx\",\"isActive\":true}",
                "{\"dayOfWeek\":1,\"startTime\":\"9h\",\"endTime\":\"17:00\",\"timezone\":\"Asia/Ho_Chi_Minh\",\"isActive\":true}",
                "{\"dayOfWeek\":1,\"startTime\":\"09:00\",\"endTime\":\"25:99\",\"timezone\":\"Asia/Ho_Chi_Minh\",\"isActive\":true}")) {
            mockMvc.perform(put(base(ws) + "/rules")
                            .with(csrf()).header("Authorization", bearerFor(member))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(1361));
        }
        assertTrue(scheduleRuleRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId()).isEmpty());
    }

    @Test
    void createBatchExceptions_withAGarbageTime_isRejectedAs400AndNoRowOfTheBatchIsSaved() throws Exception {
        Workspace ws = newWorkspace("write_exc_bad");
        User member = newMember(ws, "member");

        mockMvc.perform(post(base(ws) + "/exceptions/batch")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"exceptions\":[{\"date\":\"2026-09-10T00:00:00\",\"startTime\":\"09:00\",\"endTime\":\"12:00\","
                                + "\"type\":\"BLOCK\"},"
                                + "{\"date\":\"2026-09-11T00:00:00\",\"startTime\":\"abc\",\"endTime\":\"18:00\",\"type\":\"ADD\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1361));

        assertTrue(scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(ws.getId(), member.getId(),
                LocalDate.of(2026, 9, 1).atStartOfDay(), LocalDate.of(2026, 9, 30).atStartOfDay()).isEmpty());
    }

    @Test
    void createBatchExceptions_persistsEveryRow_withProfileIdTakenFromTheWorkspace() throws Exception {
        Workspace ws = newWorkspace("write_exc");
        User member = newMember(ws, "member");

        mockMvc.perform(post(base(ws) + "/exceptions/batch")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"exceptions\":[{\"date\":\"2026-09-10T00:00:00\",\"startTime\":\"09:00\",\"endTime\":\"12:00\","
                                + "\"type\":\"BLOCK\",\"reason\":\"khám bệnh\"},"
                                + "{\"date\":\"2026-09-11T00:00:00\",\"startTime\":\"13:00\",\"endTime\":\"18:00\","
                                + "\"type\":\"ADD\",\"reason\":\"làm bù\"}]}"))
                .andExpect(status().isOk());

        var rows = scheduleExceptionRepository.findByWorkspaceIdAndUserIdAndDateBetween(
                ws.getId(), member.getId(),
                LocalDate.of(2026, 9, 1).atStartOfDay(), LocalDate.of(2026, 9, 30).atStartOfDay());
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(r -> ws.getProfileId().equals(r.getProfileId())),
                "mọi dòng của lô phải mang profileId của workspace");
    }

    // ---------------------------------------------------------------------------------
    // upsert — trước đây là insert-mãi-mãi
    // ---------------------------------------------------------------------------------

    /**
     * Bản cũ luôn {@code new ScheduleRule()} + UUID mới, nên lượt lưu thứ hai cho CÙNG một thứ
     * trong tuần hoặc đẻ ra bản sao, hoặc đâm vào UNIQUE {@code (userId, dayOfWeek, workspaceId,
     * profileId)} mà baseline đã có sẵn. {@code PUT} phải idempotent.
     */
    @Test
    void upsertScheduleRule_calledTwiceForTheSameWeekday_updatesInPlaceInsteadOfDuplicating() throws Exception {
        Workspace ws = newWorkspace("write_upsert");
        User member = newMember(ws, "member");

        mockMvc.perform(put(base(ws) + "/rules")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleBody(1, "09:00", "17:00")))
                .andExpect(status().isOk());
        String firstId = scheduleRuleRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId()).get(0).getId();

        mockMvc.perform(put(base(ws) + "/rules")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleBody(1, "10:30", "19:00")))
                .andExpect(status().isOk());

        List<ScheduleRule> rules = scheduleRuleRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId());
        assertEquals(1, rules.size(), "lượt lưu thứ hai cho cùng thứ phải SỬA, không đẻ thêm dòng");
        assertEquals(firstId, rules.get(0).getId(), "phải là chính dòng cũ, không phải dòng mới");
        assertEquals("10:30", rules.get(0).getStartTime());
        assertEquals("19:00", rules.get(0).getEndTime());
    }

    /** Mặt đối chứng: thứ KHÁC nhau vẫn là các dòng riêng — upsert không được gộp nhầm. */
    @Test
    void upsertScheduleRule_forDifferentWeekdays_keepsThemAsSeparateRows() throws Exception {
        Workspace ws = newWorkspace("write_upsert_multi");
        User member = newMember(ws, "member");

        for (int day = 1; day <= 3; day++) {
            mockMvc.perform(put(base(ws) + "/rules")
                            .with(csrf()).header("Authorization", bearerFor(member))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(ruleBody(day, "09:00", "17:00")))
                    .andExpect(status().isOk());
        }

        assertEquals(3, scheduleRuleRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId()).size());
    }

    /** Hai người trong cùng workspace cùng đặt lịch thứ Hai — khoá tự nhiên gồm cả userId. */
    @Test
    void upsertScheduleRule_byTwoMembersOnTheSameWeekday_doesNotOverwriteEachOther() throws Exception {
        Workspace ws = newWorkspace("write_upsert_two");
        User alice = newMember(ws, "alice");
        User bob = newMember(ws, "bob");

        mockMvc.perform(put(base(ws) + "/rules").with(csrf()).header("Authorization", bearerFor(alice))
                        .contentType(MediaType.APPLICATION_JSON).content(ruleBody(1, "09:00", "17:00")))
                .andExpect(status().isOk());
        mockMvc.perform(put(base(ws) + "/rules").with(csrf()).header("Authorization", bearerFor(bob))
                        .contentType(MediaType.APPLICATION_JSON).content(ruleBody(1, "13:00", "21:00")))
                .andExpect(status().isOk());

        assertEquals("09:00", scheduleRuleRepository.findByWorkspaceIdAndUserId(ws.getId(), alice.getId()).get(0).getStartTime());
        assertEquals("13:00", scheduleRuleRepository.findByWorkspaceIdAndUserId(ws.getId(), bob.getId()).get(0).getStartTime());
    }

    // ---------------------------------------------------------------------------------
    // Nhánh từ chối nghiệp vụ — 400 có mã, không phải 500
    // ---------------------------------------------------------------------------------

    /**
     * Ô "Data Validation" của checklist Giai đoạn D tuyên bố *"reject an toàn 400 Bad Request,
     * không ra 500"* — nhưng guard ném {@code IllegalArgumentException}, mà
     * {@code GlobalExceptionHandler} không có handler cho kiểu đó ⇒ rơi xuống catch-all ⇒ **500**.
     */
    @Test
    void saveDailyAvailability_forAPastDate_isRejectedAs400WithACode_notAs500() throws Exception {
        Workspace ws = newWorkspace("write_past");
        User member = newMember(ws, "member");
        LocalDate yesterday = LocalDate.now().minusDays(1);

        mockMvc.perform(put(base(ws) + "/me/daily")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\":\"" + yesterday + "T00:00:00\",\"schedule24slot\":{\"9\":\"BUSY\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1255));

        assertTrue(dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDateBetween(
                ws.getId(), member.getId(), yesterday.atStartOfDay(), yesterday.atTime(23, 59)).isEmpty(),
                "ngày quá khứ bị từ chối thì không được ghi gì cả");
    }

    /** Giá trị lạ trong lưới 24 slot bị normalize về EMPTY, không làm vỡ request (D3 của checklist). */
    @Test
    void saveDailyAvailability_withUnknownSlotValues_normalisesThemToEmpty() throws Exception {
        Workspace ws = newWorkspace("write_norm");
        User member = newMember(ws, "member");
        LocalDate tomorrow = LocalDate.now().plusDays(1);

        mockMvc.perform(put(base(ws) + "/me/daily")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\":\"" + tomorrow + "T00:00:00\","
                                + "\"schedule24slot\":{\"9\":\"BUSY\",\"10\":\"KHONG_HOP_LE\",\"11\":\"\"}}"))
                .andExpect(status().isOk());

        var slots = dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDateBetween(
                ws.getId(), member.getId(), tomorrow.atStartOfDay(), tomorrow.atTime(23, 59))
                .get(0).getSchedule24slot();
        assertEquals("BUSY", slots.get("9"));
        assertEquals("EMPTY", slots.get("10"));
        assertEquals("EMPTY", slots.get("11"));
    }

    /** Lưu hai lần cùng một ngày phải SỬA dòng cũ — cùng ngữ nghĩa upsert như rule. */
    @Test
    void saveDailyAvailability_calledTwiceForTheSameDate_updatesInPlace() throws Exception {
        Workspace ws = newWorkspace("write_daily_twice");
        User member = newMember(ws, "member");
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        String body = "{\"date\":\"" + tomorrow + "T00:00:00\",\"schedule24slot\":{\"9\":\"%s\"}}";

        mockMvc.perform(put(base(ws) + "/me/daily").with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON).content(String.format(body, "BUSY")))
                .andExpect(status().isOk());
        mockMvc.perform(put(base(ws) + "/me/daily").with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON).content(String.format(body, "FREE")))
                .andExpect(status().isOk());

        var rows = dailyAvailabilityRepository.findByWorkspaceIdAndUserIdAndDateBetween(
                ws.getId(), member.getId(), tomorrow.atStartOfDay(), tomorrow.atTime(23, 59));
        assertEquals(1, rows.size(), "cùng một ngày phải là MỘT dòng");
        assertEquals("FREE", rows.get(0).getSchedule24slot().get("9"));
    }
}
