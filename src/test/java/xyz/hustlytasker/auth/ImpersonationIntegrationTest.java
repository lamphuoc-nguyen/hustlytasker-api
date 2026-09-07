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
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
}
