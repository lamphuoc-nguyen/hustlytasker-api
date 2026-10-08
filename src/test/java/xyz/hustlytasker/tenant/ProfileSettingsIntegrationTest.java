package xyz.hustlytasker.tenant;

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
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P8 Giai đoạn D — {@code GET}/{@code PATCH /api/v1/profiles/{profileId}/settings}.
 *
 * <h2>Test quan trọng nhất file này không phải test tính năng</h2>
 * Nó là {@link #updateSettings_preservesUnknownLegacyKeys_thatOnlyProductionDataKnowsAbout}. Kiểm kê
 * Neon (mục D4, chạy 2026-09-05) cho thấy production có <b>52 Profile, đúng 1 hàng có settings</b>, và
 * hàng đó mang hai khoá mà repo Java chưa từng biết: {@code theme} và {@code language}. Nếu đường ghi
 * thay cả map thay vì merge theo khoá, hai khoá đó biến mất vĩnh viễn ngay lần đầu chủ profile đặt màu
 * portal — không lỗi, không log, và không ai biết để khôi phục. Test đó dựng lại đúng hàng dữ liệu ấy.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ProfileSettingsIntegrationTest {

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
    @Autowired private AuditLogRepository auditLogRepository;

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

    private Profile newProfile(String name, User member, ProfileRole role) {
        return newProfile(name, member, role, null);
    }

    private Profile newProfile(String name, User member, ProfileRole role, Map<String, Object> settings) {
        Profile profile = profileRepository.save(
                Profile.builder().name(name).settings(settings).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(member.getId()).profileId(profile.getId()).role(role).build());
        return profile;
    }

    private String patchSettings(Profile profile, User caller, String json) throws Exception {
        return mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                        .with(csrf()).header("Authorization", bearerFor(caller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andReturn().getResponse().getContentAsString();
    }

    // ───────────────────────────────────────── D3/D4 · khoá lạ phải sống sót

    /**
     * ⚠️ Test này bảo vệ <b>dữ liệu production thật</b>, không phải một tính năng. Xem javadoc lớp.
     * Nếu ai đó "đơn giản hoá" đường ghi thành {@code setSettings(Map.of("portalAccent", x))}, test
     * này đỏ — và nó là thứ duy nhất sẽ đỏ.
     */
    @Test
    void updateSettings_preservesUnknownLegacyKeys_thatOnlyProductionDataKnowsAbout() throws Exception {
        User owner = newUser("d3_owner");
        Map<String, Object> legacySettings = new LinkedHashMap<>();
        legacySettings.put("theme", "dark");
        legacySettings.put("language", "vi");
        Profile profile = newProfile("D3Profile", owner, ProfileRole.OWNER, legacySettings);

        patchSettings(profile, owner, "{\"portalAccent\":\"#1a2b3c\"}");

        Map<String, Object> after = profileRepository.findById(profile.getId()).orElseThrow().getSettings();
        assertEquals("dark", after.get("theme"), "khoa la cua he cu phai song sot");
        assertEquals("vi", after.get("language"), "khoa la cua he cu phai song sot");
        assertEquals("#1a2b3c", after.get("portalAccent"));
        assertEquals(3, after.size());
    }

    /** Và chúng cũng không được LỘ ra API — giữ nguyên thứ ta không sở hữu, không công bố nó. */
    @Test
    void getSettings_exposesPortalAccentOnly_notTheWholeSettingsMap() throws Exception {
        User owner = newUser("d1_keys");
        Map<String, Object> legacySettings = new LinkedHashMap<>();
        legacySettings.put("theme", "dark");
        legacySettings.put("portalAccent", "#abc");
        Profile profile = newProfile("D1Keys", owner, ProfileRole.OWNER, legacySettings);

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/settings")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.portalAccent").value("#abc"))
                .andExpect(jsonPath("$.data.settings").doesNotExist())
                .andExpect(jsonPath("$.data.theme").doesNotExist());
    }

    /** Velox VX-D20 — the portal appearance keys: defaults, merge per key, reset on null/invalid, legacy keys kept. */
    @Test
    void portalAppearance_defaultsMergesPerKeyAndResets_withoutTouchingLegacyKeys() throws Exception {
        User owner = newUser("vx20_owner");
        Map<String, Object> legacySettings = new LinkedHashMap<>();
        legacySettings.put("theme", "dark");
        Profile profile = newProfile("VX20", owner, ProfileRole.OWNER, legacySettings);

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/settings").header("Authorization", bearerFor(owner)))
                .andExpect(jsonPath("$.data.portalTheme").value("LIGHT"))
                .andExpect(jsonPath("$.data.portalShowProjectHeader").value(true))
                .andExpect(jsonPath("$.data.portalHeaderCollapsed").value(false))
                .andExpect(jsonPath("$.data.portalShowAgencyBranding").value(true));

        patchSettings(profile, owner, "{\"portalTheme\":\"dark\",\"portalHeaderCollapsed\":true,\"portalShowAgencyBranding\":false}");
        Map<String, Object> after = profileRepository.findById(profile.getId()).orElseThrow().getSettings();
        assertEquals("DARK", after.get("portalTheme"));
        assertEquals(true, after.get("portalHeaderCollapsed"));
        assertEquals(false, after.get("portalShowAgencyBranding"));
        assertEquals("dark", after.get("theme"), "khoa la cua he cu phai song sot");

        // An unknown theme and an explicit null both go back to the default — the accent's Reset rule.
        patchSettings(profile, owner, "{\"portalTheme\":\"sepia\",\"portalHeaderCollapsed\":null}");
        after = profileRepository.findById(profile.getId()).orElseThrow().getSettings();
        assertFalse(after.containsKey("portalTheme"));
        assertFalse(after.containsKey("portalHeaderCollapsed"));
        assertEquals(false, after.get("portalShowAgencyBranding"), "a key not in the patch is kept");
    }

    // ───────────────────────────────────────── D3 · merge vs ghi đè

    /**
     * D3 — điểm ĐỐI LẬP với Giai đoạn B. Sửa mỗi {@code name} thì banner/logo phải nguyên vẹn. Nếu
     * ai đó áp ngữ nghĩa ghi-đè của {@code PATCH /users/me} vào đây, test này đỏ.
     */
    @Test
    void updateSettings_withOnlyOneField_leavesTheOthersUntouched() throws Exception {
        User owner = newUser("d3_merge");
        Profile profile = newProfile("Truoc", owner, ProfileRole.OWNER);
        profile.setBannerUrl("https://cdn.example/banner.webp");
        profile.setLogoUrl("https://cdn.example/logo.webp");
        profileRepository.save(profile);

        patchSettings(profile, owner, "{\"name\":\"Sau\"}");

        Profile after = profileRepository.findById(profile.getId()).orElseThrow();
        assertEquals("Sau", after.getName());
        assertEquals("https://cdn.example/banner.webp", after.getBannerUrl(), "vang mat = khong dung toi");
        assertEquals("https://cdn.example/logo.webp", after.getLogoUrl(), "vang mat = khong dung toi");
    }

    /** Còn null TƯỜNG MINH thì phải xoá được — nếu không, hệ cũ mất một hành vi đang có. */
    @Test
    void updateSettings_withExplicitNull_clearsThatField() throws Exception {
        User owner = newUser("d3_null");
        Profile profile = newProfile("D3Null", owner, ProfileRole.OWNER);
        profile.setBannerUrl("https://cdn.example/banner.webp");
        profile.setLogoUrl("https://cdn.example/logo.webp");
        profileRepository.save(profile);

        patchSettings(profile, owner, "{\"bannerUrl\":null}");

        Profile after = profileRepository.findById(profile.getId()).orElseThrow();
        assertNull(after.getBannerUrl(), "null tuong minh = xoa");
        assertEquals("https://cdn.example/logo.webp", after.getLogoUrl(), "van la vang mat = khong dung");
    }

    @Test
    void updateSettings_withEmptyBody_isRejectedRatherThanSilentlySucceeding() throws Exception {
        User owner = newUser("d3_empty");
        Profile profile = newProfile("D3Empty", owner, ProfileRole.OWNER);

        mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                        .with(csrf()).header("Authorization", bearerFor(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1233));
    }

    // ───────────────────────────────────────── D2 · portalAccent

    @Test
    void updateSettings_withValidAccent_acceptsBothShortAndLongHexForms() throws Exception {
        User owner = newUser("d2_hex");
        Profile profile = newProfile("D2Hex", owner, ProfileRole.OWNER);

        patchSettings(profile, owner, "{\"portalAccent\":\"#abc\"}");
        assertEquals("#abc",
                profileRepository.findById(profile.getId()).orElseThrow().getSettings().get("portalAccent"));

        patchSettings(profile, owner, "{\"portalAccent\":\"#A1B2C3\"}");
        assertEquals("#A1B2C3",
                profileRepository.findById(profile.getId()).orElseThrow().getSettings().get("portalAccent"));
    }

    /**
     * ⚠️ Ghim một hành vi trông như lỗi nhưng KHÔNG phải: màu sai định dạng thì XOÁ khoá, không ném
     * lỗi ({@code profile-actions.ts:376-378}). Đó là cách nút "quay về màu mặc định" của giao diện
     * cũ hoạt động — gửi chuỗi rỗng lên. Đổi thành ném lỗi sẽ làm nút đó hỏng.
     */
    @Test
    void updateSettings_withInvalidAccent_clearsTheKeyInsteadOfFailing() throws Exception {
        User owner = newUser("d2_bad");
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("portalAccent", "#abc");
        settings.put("theme", "dark");
        Profile profile = newProfile("D2Bad", owner, ProfileRole.OWNER, settings);

        for (String bad : List.of("\"\"", "\"khong-phai-mau\"", "\"#12345\"", "\"rgb(1,2,3)\"", "null")) {
            // đặt lại màu hợp lệ trước mỗi vòng để đo đúng lượt xoá
            patchSettings(profile, owner, "{\"portalAccent\":\"#abc\"}");

            mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                            .with(csrf()).header("Authorization", bearerFor(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"portalAccent\":" + bad + "}"))
                    .andExpect(status().isOk());

            Map<String, Object> after = profileRepository.findById(profile.getId()).orElseThrow().getSettings();
            assertFalse(after.containsKey("portalAccent"), "gia tri sai dinh dang phai XOA khoa: " + bad);
            assertEquals("dark", after.get("theme"), "va khong duoc lam mat khoa khac");
        }
    }

    // ───────────────────────────────────────── D2 · guard OWNER

    @Test
    void updateSettings_asNonOwnerMember_isForbidden() throws Exception {
        User owner = newUser("d2_owner");
        User member = newUser("d2_member");
        Profile profile = newProfile("D2Guard", owner, ProfileRole.OWNER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(member.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bi doi ten\"}"))
                .andExpect(status().isForbidden());

        assertEquals("D2Guard", profileRepository.findById(profile.getId()).orElseThrow().getName());
    }

    /** IDOR — người ngoài hoàn toàn (không có ProfileAccess) không được đọc lẫn ghi. */
    @Test
    void settings_areInvisibleAndUnwritableToAnOutsider() throws Exception {
        User owner = newUser("d2_in");
        User outsider = newUser("d2_out");
        Profile profile = newProfile("D2Outsider", owner, ProfileRole.OWNER);

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/settings")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                        .with(csrf()).header("Authorization", bearerFor(outsider))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bi chiem\"}"))
                .andExpect(status().isForbidden());

        assertEquals("D2Outsider", profileRepository.findById(profile.getId()).orElseThrow().getName());
    }

    // ───────────────────────────────────────── D1 · đọc

    @Test
    void getSettings_isReadableByAnyMember_andReportsTheirOwnRole() throws Exception {
        User owner = newUser("d1_owner");
        User member = newUser("d1_member");
        Profile profile = newProfile("D1Read", owner, ProfileRole.OWNER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(member.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/settings")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("D1Read"))
                .andExpect(jsonPath("$.data.callerRole").value("USER"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/settings")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.callerRole").value("OWNER"));
    }

    // ───────────────────────────────────────── D2 · tên

    @Test
    void updateSettings_withBlankName_isRejectedWithTheVerbatimLegacyMessage() throws Exception {
        User owner = newUser("d2_blank");
        Profile profile = newProfile("D2Blank", owner, ProfileRole.OWNER);

        mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                        .with(csrf()).header("Authorization", bearerFor(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1234))
                .andExpect(jsonPath("$.message").value("Tên Profile không được để trống."));
    }

    @Test
    void updateSettings_withOverlongName_isRejectedAtFiftyChars() throws Exception {
        User owner = newUser("d2_long");
        Profile profile = newProfile("D2Long", owner, ProfileRole.OWNER);

        mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                        .with(csrf()).header("Authorization", bearerFor(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + "x".repeat(51) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1235));

        // đúng 50 thì qua — ghim vị trí biên, không chỉ ghim "có chặn"
        patchSettings(profile, owner, "{\"name\":\"" + "y".repeat(50) + "\"}");
        assertEquals("y".repeat(50), profileRepository.findById(profile.getId()).orElseThrow().getName());
    }

    /** Tên được TRIM trước khi lưu, đúng hệ cũ (`data.name.trim()`). */
    @Test
    void updateSettings_trimsTheNameBeforeStoringIt() throws Exception {
        User owner = newUser("d2_trim");
        Profile profile = newProfile("D2Trim", owner, ProfileRole.OWNER);

        patchSettings(profile, owner, "{\"name\":\"   Ten co khoang trang   \"}");

        assertEquals("Ten co khoang trang",
                profileRepository.findById(profile.getId()).orElseThrow().getName());
    }

    // ───────────────────────────────────────── D5 · audit

    /**
     * D5 — ⚠️ tên action là {@code profile.updated} (nguyên văn hệ cũ), KHÔNG phải
     * {@code profile.settings_updated} mà checklist ghi. Chuỗi này là DỮ LIỆU mà bộ lọc audit của P7
     * hiển thị cho người dùng, và dữ liệu Neon cũ đã mang tên cũ — đặt tên khác sẽ tách một hành động
     * thành hai mục trong bộ lọc. Xem `P8-12`.
     */
    @Test
    void updateSettings_writesAuditRow_underTheLegacyActionName() throws Exception {
        User owner = newUser("d5_audit");
        Profile profile = newProfile("D5Audit", owner, ProfileRole.OWNER);

        patchSettings(profile, owner, "{\"name\":\"Da doi ten\"}");

        List<AuditLog> rows = auditLogRepository.findAll().stream()
                .filter(r -> profile.getId().equals(r.getTargetId()))
                .toList();

        assertEquals(1, rows.size());
        AuditLog row = rows.get(0);
        assertEquals("profile.updated", row.getAction());
        assertEquals("Profile", row.getTargetType());
        assertEquals(owner.getId(), row.getActorUserId());
        assertNull(row.getWorkspaceId(), "hanh dong cap Profile khong gan workspace nao");
        assertEquals(profile.getId(), row.getProfileId(), "truc tenant thu hai — thu V14 mo ra");
    }

    /** Lượt bị guard chặn không được để lại dòng audit "đã sửa". */
    @Test
    void updateSettings_rejectedByGuard_writesNoAuditRow() throws Exception {
        User owner = newUser("d5_noaudit_owner");
        User member = newUser("d5_noaudit_member");
        Profile profile = newProfile("D5NoAudit", owner, ProfileRole.OWNER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(member.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Khong duoc phep\"}"))
                .andExpect(status().isForbidden());

        assertTrue(auditLogRepository.findAll().stream()
                .noneMatch(r -> profile.getId().equals(r.getTargetId())));
    }

    @Test
    void settings_requireAuthentication() throws Exception {
        User owner = newUser("d_anon");
        Profile profile = newProfile("DAnon", owner, ProfileRole.OWNER);

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/settings"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(patch("/api/v1/profiles/" + profile.getId() + "/settings")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"An danh\"}"))
                .andExpect(status().isUnauthorized());
    }
}
