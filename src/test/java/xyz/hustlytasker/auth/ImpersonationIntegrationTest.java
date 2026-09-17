package xyz.hustlytasker.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.CookieUtil;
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

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P5 Giai đoạn D — biên giới HTTP của {@code POST /api/auth/impersonate}.
 *
 * <h2>Vì sao phải là test tích hợp, không phải Mockito</h2>
 * Ba mệnh đề dưới đây <b>không tồn tại ở tầng method</b>, nên một unit test không thể chứng minh
 * hay bác bỏ chúng — cùng lý lẽ {@code PresenceIntegrationTest} đã ghi cho P4:
 * <ul>
 *   <li><b>Endpoint có đòi đăng nhập không.</b> {@code WebAuthController} gắn
 *       {@code @RequestMapping("/api/auth")}, mà {@code /api/auth/**} nằm trong {@code publicPaths}
 *       ⇒ trước lượt này hai đường dẫn đóng vai là <b>permitAll</b>. Thứ duy nhất chặn một request
 *       nặc danh là {@code userDetails.getId()} ném NPE ⇒ 500: một tai nạn, không phải guard. Gọi
 *       thẳng {@code authService.impersonate(...)} sẽ không bao giờ nhìn thấy chuyện đó.</li>
 *   <li><b>Claim {@code impersonatorId} có đi hết vòng không</b> — nó chỉ tồn tại khi
 *       {@code JwtAuthenticationFilter} thật chạy và nạp lại vào {@code CustomUserDetails}.</li>
 *   <li><b>H22 có chặn đúng ở đường thật không</b> — nhánh này phụ thuộc việc controller đọc được
 *       claim từ token và truyền xuống service.</li>
 * </ul>
 *
 * <h2>Trạng thái trước lượt này</h2>
 * Endpoint <b>không có guard phân quyền nào</b>: bất kỳ người dùng đã đăng nhập nào cũng đổi được
 * sang token của bất kỳ tài khoản nào, kể cả ADMIN. Ô "Guard Quyền (Authorization)" và "Test Phân
 * quyền: MEMBER không thể gọi /impersonate" của {@code P5_IMPERSONATION_CHECKLIST.md} đều đã đánh
 * {@code [x]} trong khi không cái nào tồn tại. Chốt 2026-09-07 qua {@code AskUserQuestion}:
 * chỉ {@code UserRole.ADMIN}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ImpersonationIntegrationTest {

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

    private static final String PASSWORD = "OldPass@2026x";

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;

    private User newUser(String prefix, UserRole role) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .password(passwordEncoder.encode(PASSWORD))
                .role(role)
                .emailVerified(true)
                .sessionVersion(0)
                .build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private String body(String targetUserId) {
        return "{\"targetUserId\":\"" + targetUserId + "\"}";
    }

    // ---------------------------------------------------------------------------------
    // Lá chắn 1 — endpoint không còn nằm trong vùng permitAll
    // ---------------------------------------------------------------------------------

    /**
     * ⚠️ Test này ghim {@code SecurityConfig}, không ghim service. Trước lượt sửa, request nặc danh
     * đi lọt qua {@code permitAll} và chết bằng NPE ⇒ <b>500</b>. 500 và 401 đều "không cấp token",
     * nên một test chỉ kiểm "không có token trong response" sẽ xanh ở CẢ HAI trạng thái và không
     * nói được gì. Vì thế phải khẳng định đúng mã 401.
     */
    @Test
    void impersonate_withoutAnyCredentials_isRejectedAsUnauthenticated_notAsServerError() throws Exception {
        User victim = newUser("imp_anon_victim", UserRole.USER);

        mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(victim.getId())))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void impersonateRevert_withoutAnyCredentials_isAlsoRejected() throws Exception {
        mockMvc.perform(post("/api/auth/impersonate/revert").with(csrf()))
                .andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------------------------
    // Lá chắn 2 — guard phân quyền, qua chuỗi filter thật
    // ---------------------------------------------------------------------------------

    /** Ô "Test Phân quyền" của checklist Giai đoạn D — trước lượt này nó không tồn tại. */
    @Test
    void impersonate_byAnOrdinaryLoggedInUser_isForbiddenAndIssuesNoCookie() throws Exception {
        User attacker = newUser("imp_attacker", UserRole.USER);
        User victim = newUser("imp_victim", UserRole.USER);

        var result = mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(attacker))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(victim.getId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1250))
                .andReturn();

        // Mệnh đề thật của lỗ hổng cũ: không có credential nào của nạn nhân rời khỏi server.
        assertNull(result.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE));
        assertNull(result.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE));
    }

    /**
     * Cùng lỗ hổng, phiên bản tệ nhất: người thường đóng vai một ADMIN. Trước lượt sửa đây là
     * đường leo thang đặc quyền trọn vẹn — bất kỳ tài khoản nào cũng trở thành quản trị viên.
     */
    @Test
    void impersonate_ordinaryUserTargetingAnAdmin_isForbidden() throws Exception {
        User attacker = newUser("imp_esc_attacker", UserRole.USER);
        User admin = newUser("imp_esc_admin", UserRole.ADMIN);

        mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(attacker))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(admin.getId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1250));
    }

    /** Guard người gọi chạy trước lượt đọc target ⇒ id không có thật vẫn ra 1250, không phải 404. */
    @Test
    void impersonate_nonAdminCannotTellExistingTargetsFromMissingOnes() throws Exception {
        User attacker = newUser("imp_oracle", UserRole.USER);

        mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(attacker))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("khong-ton-tai-" + UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1250));
    }

    // ---------------------------------------------------------------------------------
    // Lá chắn 3 — đường thành công, và claim đi hết vòng
    // ---------------------------------------------------------------------------------

    @Test
    void impersonate_byASystemAdmin_issuesATokenCarryingTheImpersonatorClaim() throws Exception {
        User admin = newUser("imp_ok_admin", UserRole.ADMIN);
        User victim = newUser("imp_ok_victim", UserRole.USER);

        var result = mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(victim.getId())))
                .andExpect(status().isOk())
                .andReturn();

        String access = result.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();
        assertNotNull(access);
        // Token mang danh NẠN NHÂN nhưng ghi lại AI đang đóng vai — đây là toàn bộ lý do claim tồn tại.
        assertEquals(victim.getId(), jwtUtil.extractUserId(access));
        assertEquals(admin.getId(), jwtUtil.extractImpersonatorId(access));
    }

    /** Tài khoản bị khoá vĩnh viễn: admin không được cấp token cho một phiên chính chủ vào không được. */
    @Test
    void impersonate_targetWithLockedRole_isRejected() throws Exception {
        User admin = newUser("imp_locked_admin", UserRole.ADMIN);
        User locked = newUser("imp_locked_target", UserRole.LOCKED);

        mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(locked.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1251));
    }

    // ---------------------------------------------------------------------------------
    // Lá chắn 4 — OPEN_ITEMS H22 (P8-7), đo ở đường thật
    // ---------------------------------------------------------------------------------

    /**
     * H22 / sequence P8 msg#17. Món nợ này được ghi từ 2026-09-04 với điều kiện kích hoạt là
     * "ngày P5 viết dòng code đầu tiên" — và P5 viết nó ngày 2026-09-06 mà không đóng nhánh này.
     *
     * <p>Vì sao nó đáng giá: {@code changePassword} bump {@code sessionVersion} và thu hồi mọi
     * refresh token, nên một admin đang đóng vai sẽ <b>đá nạn nhân khỏi MỌI thiết bị</b> bằng một
     * hành động nạn nhân không hề thực hiện. Mật khẩu hiện tại là rào chắn độc lập và KHÔNG thay
     * thế guard này: một admin vừa reset mật khẩu hộ ai đó thì biết mật khẩu hiện tại của họ.
     */
    @Test
    void changePassword_isBlockedWhileImpersonating_andTheVictimKeepsTheirSession() throws Exception {
        User admin = newUser("h22_admin", UserRole.ADMIN);
        User victim = newUser("h22_victim", UserRole.USER);

        var impersonation = mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(victim.getId())))
                .andExpect(status().isOk())
                .andReturn();
        String impersonatedAccess = impersonation.getResponse()
                .getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", "Bearer " + impersonatedAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"BrandNew@2026x\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1252));

        // Hệ quả mà nhánh này bảo vệ, đo tận nơi: `sessionVersion` KHÔNG bị bump, nên token của
        // chính nạn nhân vẫn sống. Thiếu dòng này thì test trên chỉ chứng minh "có ném lỗi", không
        // chứng minh "không có tác dụng phụ nào kịp xảy ra".
        assertEquals(0, userRepository.findById(victim.getId()).orElseThrow().getSessionVersion());
    }

    /** Mặt đối chứng: cùng người đó, phiên đăng nhập BÌNH THƯỜNG thì đổi mật khẩu được. */
    @Test
    void changePassword_stillWorksOnANormalNonImpersonatedSession() throws Exception {
        User user = newUser("h22_normal", UserRole.USER);

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"BrandNew@2026x\"}"))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------------------------
    // Lá chắn 5 — P5 MỤC 5 (2026-09-08): revert thu hồi ĐÚNG phiên đóng vai
    // ---------------------------------------------------------------------------------

    /**
     * ⚠️ Trước lượt vá này {@code revertImpersonation} không nhận refresh token của phiên đang thoát
     * ra và không thu hồi gì — session của NẠN NHÂN (tạo lúc {@code impersonate}) sống đủ 7 ngày sau
     * khi admin đã "thoát vai". Đo tận nơi: refresh token cũ đó không dùng lại được sau revert.
     */
    @Test
    void revertImpersonation_revokesTheImpersonationSession_soItsRefreshTokenNoLongerWorks() throws Exception {
        User admin = newUser("revert_admin", UserRole.ADMIN);
        User victim = newUser("revert_victim", UserRole.USER);

        var impersonation = mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(victim.getId())))
                .andExpect(status().isOk())
                .andReturn();
        String impersonatedAccess = impersonation.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();
        String impersonatedRefresh = impersonation.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE).getValue();

        mockMvc.perform(post("/api/auth/impersonate/revert")
                        .with(csrf()).header("Authorization", "Bearer " + impersonatedAccess)
                        .cookie(new jakarta.servlet.http.Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonatedRefresh)))
                .andExpect(status().isOk());

        // Hệ quả thật, không chỉ "revert trả 200": refresh token của phiên đóng vai đã bị revoke.
        mockMvc.perform(post("/api/auth/refresh")
                        .with(csrf())
                        .cookie(new jakarta.servlet.http.Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonatedRefresh)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1005));
    }

    /**
     * Mặt đối chứng: revert chỉ thu hồi ĐÚNG phiên đóng vai, không phải MỌI phiên của nạn nhân. Một
     * session ĐĂNG NHẬP THẬT của nạn nhân (không liên quan tới lượt đóng vai) phải sống sót.
     */
    @Test
    void revertImpersonation_doesNotTouchTheVictimsOwnUnrelatedSession() throws Exception {
        User admin = newUser("revert_scoped_admin", UserRole.ADMIN);
        User victim = newUser("revert_scoped_victim", UserRole.USER);

        var victimLogin = mockMvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailOrUsername\":\"" + victim.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String victimsOwnRefresh = victimLogin.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE).getValue();

        var impersonation = mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(victim.getId())))
                .andExpect(status().isOk())
                .andReturn();
        String impersonatedAccess = impersonation.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();
        String impersonatedRefresh = impersonation.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE).getValue();

        mockMvc.perform(post("/api/auth/impersonate/revert")
                        .with(csrf()).header("Authorization", "Bearer " + impersonatedAccess)
                        .cookie(new jakarta.servlet.http.Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonatedRefresh)))
                .andExpect(status().isOk());

        // Phiên đóng vai chết, nhưng phiên đăng nhập THẬT của nạn nhân vẫn sống nguyên.
        mockMvc.perform(post("/api/auth/refresh")
                        .with(csrf())
                        .cookie(new jakarta.servlet.http.Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, victimsOwnRefresh)))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------------------------
    // Lá chắn 6 — P5 MỤC 5: trần trên /impersonate
    // ---------------------------------------------------------------------------------

    /** {@code RateLimitService.isImpersonateAllowed} — 20/giờ/admin, đọc TRƯỚC guard phân quyền. */
    @Test
    void impersonate_isRateLimited_afterTwentyCallsInAnHour() throws Exception {
        User admin = newUser("imp_rl_admin", UserRole.ADMIN);
        User victim = newUser("imp_rl_victim", UserRole.USER);

        for (int i = 0; i < 20; i++) {
            mockMvc.perform(post("/api/auth/impersonate")
                            .with(csrf()).header("Authorization", bearerFor(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body(victim.getId())))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(victim.getId())))
                .andExpect(status().isTooManyRequests());
    }

    // ---------------------------------------------------------------------------------
    // Lá chắn 7 — P5 Giai đoạn D, ô "Test Audit Log xuyên hành động" (còn mở duy nhất, đóng 2026-09-08)
    // ---------------------------------------------------------------------------------

    /**
     * Hook đã có từ trước ({@code AuditLogServiceImpl} đọc {@code CustomUserDetails.getImpersonatorId()}
     * và bọc vào {@code afterData}), nhưng chưa có test nào đi qua nó — hook chỉ chạy khi có
     * {@code SecurityContext} thật, nên phải là test tích hợp qua một endpoint có ghi audit thật.
     *
     * <p>{@code PATCH /api/v1/profiles/{id}/settings} ({@code ProfileServiceImpl.updateProfileSettings} →
     * {@code profile.updated}) — nạn nhân là OWNER của một profile. Trước OC B1 test này đi qua
     * {@code PATCH /api/v1/users/me}; đường đó nay bị CHẶN khi đóng vai (Q-OC-1), nên hook được ghim qua một
     * thao tác vẫn hợp lệ trong phiên đóng vai.
     *
     * <p>Mệnh đề cần chứng minh: dòng {@code AuditLog} ghi {@code actorUserId = nạn nhân} (người
     * "thực hiện" thao tác theo góc nhìn của endpoint) NHƯNG {@code afterData} mang theo
     * {@code impersonatorId = admin} — cả hai danh tính, để không đổ oan cho nạn nhân.
     */
    @Test
    void auditLog_forAnActionPerformedWhileImpersonating_recordsBothTheVictimAndTheImpersonator() throws Exception {
        User admin = newUser("audit_imp_admin", UserRole.ADMIN);
        User victim = newUser("audit_imp_victim", UserRole.USER);
        Profile victimsProfile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(victim.getId()).profileId(victimsProfile.getId()).role(ProfileRole.OWNER).build());

        var impersonation = mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(victim.getId())))
                .andExpect(status().isOk())
                .andReturn();
        String impersonatedAccess = impersonation.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();

        mockMvc.perform(patch("/api/v1/profiles/" + victimsProfile.getId() + "/settings")
                        .with(csrf()).header("Authorization", "Bearer " + impersonatedAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Sửa bởi admin đóng vai\"}"))
                .andExpect(status().isOk());

        List<AuditLog> rows = auditLogRepository.findAll().stream()
                .filter(row -> "profile.updated".equals(row.getAction())
                        && victim.getId().equals(row.getActorUserId()))
                .toList();
        assertEquals(1, rows.size(), "phải có đúng một dòng audit cho lượt sửa hồ sơ này");
        AuditLog row = rows.get(0);
        assertNotNull(row.getAfterData(), "afterData phải mang chú thích impersonatorId");
        assertTrue(row.getAfterData().contains(admin.getId()),
                "afterData phải nêu đúng admin đang đóng vai, không phải một id khác");

        // Mặt đối chứng ngay trong cùng test: một dòng audit từ phiên KHÔNG đóng vai không mang chú
        // thích này — nếu không, giả thuyết "hook luôn ghi impersonatorId bất kể có đóng vai hay
        // không" cũng làm test trên xanh mà không chứng minh được gì.
        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"Admin tự sửa hồ sơ của chính mình\"}"))
                .andExpect(status().isOk());
        AuditLog normalRow = auditLogRepository.findAll().stream()
                .filter(r -> "user.profile_updated".equals(r.getAction()) && admin.getId().equals(r.getActorUserId()))
                .findFirst().orElseThrow();
        assertFalse(normalRow.getAfterData() != null && normalRow.getAfterData().contains("impersonatorId"),
                "phiên KHÔNG đóng vai không được có chú thích impersonatorId");
    }

    // ---------------------------------------------------------------------------------
    // Lá chắn 8 — refresh keeps the impersonation, /me names the impersonator, no admin-on-admin
    // ---------------------------------------------------------------------------------

    /**
     * OC B1 (OPEN_ITEMS N47-5, Q-OC-1 chốt 2026-09-17): trước đây chỉ đổi mật khẩu bị chặn khi đóng vai. Admin đóng vai
     * đổi được tài khoản ngân hàng + QR nhận lương của nạn nhân ⇒ lương chuyển nhầm người. Nay mọi đường ghi HỒ SƠ CÁ
     * NHÂN ({@code PATCH /me}, avatar, QR nhận tiền) ⇒ 403/1252, và không đổi gì. Bố cục dashboard KHÔNG thuộc hồ sơ và
     * FE lưu tự động ⇒ vẫn cho ghi.
     */
    @Test
    void personalProfileWrites_duringImpersonation_areBlockedAndChangeNothing_butDashboardLayoutStillSaves() throws Exception {
        User admin = newUser("imp_profile_admin", UserRole.ADMIN);
        User victim = newUser("imp_profile_victim", UserRole.USER);
        victim.setNickname("ten that");
        victim.setPhoneNumber("0900000001");
        victim.setPaymentBankName("VCB");
        victim.setPaymentAccountNum("111111");
        userRepository.save(victim);
        String impersonatedAccess = impersonateAs(admin, victim).getResponse()
                .getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();
        String bearer = "Bearer " + impersonatedAccess;
        org.springframework.mock.web.MockMultipartFile image = new org.springframework.mock.web.MockMultipartFile(
                "file", "x.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 0, 0, 0});

        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"doi boi admin\",\"phoneNumber\":\"0999999999\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1252));
        mockMvc.perform(multipart("/api/v1/users/me/payment-qr").file(image)
                        .param("bankName", "ACB").param("accountNum", "999999")
                        .with(csrf()).header("Authorization", bearer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1252));
        mockMvc.perform(multipart("/api/v1/users/me/avatar").file(image)
                        .with(csrf()).header("Authorization", bearer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1252));

        User after = userRepository.findById(victim.getId()).orElseThrow();
        assertEquals("ten that", after.getNickname());
        assertEquals("0900000001", after.getPhoneNumber());
        assertEquals("VCB", after.getPaymentBankName());
        assertEquals("111111", after.getPaymentAccountNum());

        mockMvc.perform(put("/api/v1/users/me/dashboard-layout")
                        .with(csrf()).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"widgets\":[\"salary\"]}"))
                .andExpect(status().isOk());
    }

    /** Mặt đối chứng của B1: phiên thường (không claim {@code impersonatorId}) vẫn tự sửa hồ sơ được. */
    @Test
    void personalProfileWrites_onANormalSession_stillWork() throws Exception {
        User user = newUser("imp_profile_normal", UserRole.USER);
        mockMvc.perform(patch("/api/v1/users/me")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"tu sua\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("tu sua"));
    }

    private org.springframework.test.web.servlet.MvcResult impersonateAs(User admin, User target) throws Exception {
        return mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(target.getId())))
                .andExpect(status().isOk())
                .andReturn();
    }

    /**
     * Before V26 the impersonator lived only in the 15-minute access token and refresh issued a plain one:
     * the session quietly became the target's own, revert answered 400, and the H22 block stopped applying.
     */
    @Test
    void refresh_duringImpersonation_keepsTheImpersonatorClaim_andRevertStillWorks() throws Exception {
        User admin = newUser("imp_refresh_admin", UserRole.ADMIN);
        User victim = newUser("imp_refresh_victim", UserRole.USER);
        String impersonatedRefresh = impersonateAs(admin, victim).getResponse()
                .getCookie(CookieUtil.REFRESH_TOKEN_COOKIE).getValue();

        var refreshed = mockMvc.perform(post("/api/auth/refresh")
                        .with(csrf())
                        .cookie(new jakarta.servlet.http.Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonatedRefresh)))
                .andExpect(status().isOk())
                .andReturn();
        String refreshedAccess = refreshed.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();
        String refreshedRefresh = refreshed.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE).getValue();

        assertEquals(victim.getId(), jwtUtil.extractUserId(refreshedAccess));
        assertEquals(admin.getId(), jwtUtil.extractImpersonatorId(refreshedAccess));

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + refreshedAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(victim.getId()))
                .andExpect(jsonPath("$.data.impersonator.id").value(admin.getId()))
                .andExpect(jsonPath("$.data.impersonator.username").value(admin.getUsername()));

        mockMvc.perform(post("/api/auth/impersonate/revert")
                        .with(csrf()).header("Authorization", "Bearer " + refreshedAccess)
                        .cookie(new jakarta.servlet.http.Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, refreshedRefresh)))
                .andExpect(status().isOk());
    }

    /** An impersonation must not outlive the impersonator's admin role — refresh stops working once it's gone. */
    @Test
    void refresh_ofAnImpersonationSession_isRefusedOnceTheImpersonatorIsNoLongerAdmin() throws Exception {
        User admin = newUser("imp_demoted_admin", UserRole.ADMIN);
        User victim = newUser("imp_demoted_victim", UserRole.USER);
        String impersonatedRefresh = impersonateAs(admin, victim).getResponse()
                .getCookie(CookieUtil.REFRESH_TOKEN_COOKIE).getValue();

        User demoted = userRepository.findById(admin.getId()).orElseThrow();
        demoted.setRole(UserRole.USER);
        userRepository.save(demoted);

        mockMvc.perform(post("/api/auth/refresh")
                        .with(csrf())
                        .cookie(new jakarta.servlet.http.Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonatedRefresh)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1005));
    }

    @Test
    void impersonate_anotherSystemAdmin_isForbiddenAndIssuesNoCookie() throws Exception {
        User admin = newUser("imp_aoa_admin", UserRole.ADMIN);
        User otherAdmin = newUser("imp_aoa_target", UserRole.ADMIN);

        var result = mockMvc.perform(post("/api/auth/impersonate")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(otherAdmin.getId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1358))
                .andReturn();

        assertNull(result.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE));
        assertNull(result.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE));
    }

    @Test
    void me_onANormalSession_reportsNoImpersonator() throws Exception {
        User user = newUser("imp_me_normal", UserRole.USER);

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.impersonator").value(nullValue()));
    }
}
