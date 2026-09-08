package xyz.hustlytasker.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.service.TokenEncryptionService;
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

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P2 lượt 2 (`PROMPT_P_REMAINING.md` MỤC 3, Giai đoạn E–H) — luồng OAuth connect/callback/scan/
 * refresh/revoke thật cho Google Drive, qua HTTP tới Postgres thật, với Google giả lập bằng một
 * {@code com.sun.net.httpserver.HttpServer} nhúng (JDK thuần, không thêm dependency — cùng tinh
 * thần tiết kiệm dependency mà F06 theo cho Mux).
 *
 * <p>Bắt buộc phải có lớp này: {@code AvailabilityServiceImplTest}-style Mockito không chạm được
 * kiểu enum Postgres/FK/encrypt-decrypt round-trip thật, và ba lệnh gọi Google (token exchange,
 * userinfo, files.list, revoke) không có gì để chứng minh chúng thật sự nói đúng ngôn ngữ của Google
 * (form-encoded body, query param đúng tên) nếu không có một server thật ở đầu bên kia.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class GoogleDriveIntegrationOAuthTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private static HttpServer googleMock;
    private static final AtomicInteger revokeCallCount = new AtomicInteger(0);
    // Trần nhỏ CHỈ để test 1262 không cần bịa 200 file thật — override qua @DynamicPropertySource.
    private static final int TEST_MAX_FILES_PER_SCAN = 3;

    @BeforeAll
    static void startGoogleMock() throws IOException {
        googleMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        googleMock.createContext("/token", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String json;
            int status = 200;
            if (body.contains("code=valid-code")) {
                json = "{\"access_token\":\"access-1\",\"refresh_token\":\"refresh-1\",\"expires_in\":3600}";
            } else if (body.contains("code=bad-code")) {
                status = 400;
                json = "{\"error\":\"invalid_grant\"}";
            } else if (body.contains("refresh_token=refresh-1")) {
                // Google KHÔNG luôn trả refresh_token mới — cố ý bỏ trường này để test "giữ cái cũ".
                json = "{\"access_token\":\"access-refreshed\",\"expires_in\":3600}";
            } else {
                status = 400;
                json = "{\"error\":\"invalid_request\"}";
            }
            sendJson(exchange, status, json);
        });

        googleMock.createContext("/oauth2/v2/userinfo", exchange ->
                sendJson(exchange, 200, "{\"email\":\"drive-user@example.com\"}"));

        googleMock.createContext("/revoke", exchange -> {
            revokeCallCount.incrementAndGet();
            sendJson(exchange, 200, "{}");
        });

        googleMock.createContext("/drive/v3/files", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            String folderId = extractFolderId(query);
            String json = switch (folderId) {
                case "folder-ok" -> "{\"files\":["
                        + "{\"id\":\"f1\",\"name\":\"shot_001.mp4\",\"mimeType\":\"video/mp4\",\"size\":\"1024\"},"
                        + "{\"id\":\"f2\",\"name\":\"sub\",\"mimeType\":\"application/vnd.google-apps.folder\"},"
                        + "{\"id\":\"f3\",\"name\":\"brief\",\"mimeType\":\"application/vnd.google-apps.document\"}"
                        + "]}";
                case "folder-too-many" -> "{\"files\":["
                        + "{\"id\":\"g1\",\"name\":\"a.mp4\",\"mimeType\":\"video/mp4\",\"size\":\"1\"},"
                        + "{\"id\":\"g2\",\"name\":\"b.mp4\",\"mimeType\":\"video/mp4\",\"size\":\"1\"},"
                        + "{\"id\":\"g3\",\"name\":\"c.mp4\",\"mimeType\":\"video/mp4\",\"size\":\"1\"},"
                        + "{\"id\":\"g4\",\"name\":\"d.mp4\",\"mimeType\":\"video/mp4\",\"size\":\"1\"}"
                        + "]}";
                default -> "{\"files\":[]}";
            };
            sendJson(exchange, 200, json);
        });

        googleMock.start();
    }

    @AfterAll
    static void stopGoogleMock() {
        googleMock.stop(0);
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static final Pattern FOLDER_ID_IN_Q = Pattern.compile("'([a-zA-Z0-9_-]+)'\\s*in\\s*parents");

    private static String extractFolderId(String rawQuery) {
        String decoded = java.net.URLDecoder.decode(rawQuery, StandardCharsets.UTF_8);
        Matcher m = FOLDER_ID_IN_Q.matcher(decoded);
        return m.find() ? m.group(1) : "";
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));

        // Bắt buộc CloudScannerImpl/GoogleOAuthClientImpl thật thay vì Fake* — mặc định của profile
        // local là mock=true (xem application-local.yml), nên lớp này phải tự lật lại.
        registry.add("app.integration.mock", () -> "false");
        registry.add("app.integration.max-files-per-scan", () -> TEST_MAX_FILES_PER_SCAN);
        registry.add("app.oauth2.google.client-id", () -> "test-client-id");
        registry.add("app.oauth2.google.client-secret", () -> "test-client-secret");
        registry.add("app.base-url", () -> "http://localhost:8080");

        registry.add("app.integration.google.auth-base-url", () -> mockBaseUrl());
        registry.add("app.integration.google.token-base-url", () -> mockBaseUrl());
        registry.add("app.integration.google.api-base-url", () -> mockBaseUrl());
    }

    private static String mockBaseUrl() {
        return "http://127.0.0.1:" + googleMock.getAddress().getPort();
    }

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private IntegrationTokenRepository integrationTokenRepository;
    @Autowired private TokenEncryptionService tokenEncryptionService;
    @Autowired private TaskRepository taskRepository;

    private Workspace newWorkspace(String prefix) {
        Profile profile = profileRepository.save(
                Profile.builder().name(prefix + "_profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(prefix + "_ws_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
    }

    /**
     * ADMIN, không MEMBER: quét thư mục thành công gọi tới {@code TaskService.createTaskBatch}, đòi
     * ADMIN+ ({@code TaskServiceImpl.createTask}/`createTaskBatch`) — khác {@code scanFolder}'s own
     * guard chỉ đòi MEMBER. Không test nào ở đây kiểm phân biệt MEMBER-vs-ADMIN riêng (đã có ở
     * `IntegrationScanIntegrationTest`), nên dùng ADMIN xuyên suốt cho đơn giản.
     */
    private User newMember(Workspace ws, String prefix) {
        User user = userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        return user;
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private String connectPath(Workspace ws) {
        return "/api/v1/workspaces/" + ws.getId() + "/integrations/google/connect";
    }

    // ------------------------------------------------------------------------------------------
    // Connect
    // ------------------------------------------------------------------------------------------

    @Test
    void connect_returnsAnAuthorizationUrlPointingAtTheMockAuthServer_withDriveReadonlyScopeAndState() throws Exception {
        Workspace ws = newWorkspace("connect_ok");
        User member = newMember(ws, "member");

        String raw = mockMvc.perform(post(connectPath(ws)).with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        Map<?, ?> body = objectMapper.readValue(raw, Map.class);
        String url = (String) body.get("authorizationUrl");
        assertTrue(url.startsWith(mockBaseUrl() + "/o/oauth2/v2/auth"), url);
        assertTrue(url.contains("scope=https://www.googleapis.com/auth/drive.readonly"), url);
        assertTrue(url.contains("email"), url);
        assertTrue(url.contains("access_type=offline"), url);
        assertTrue(url.contains("prompt=consent"), url);
        assertTrue(url.contains("state="), url);
    }

    /** Trần 5 lượt/60s — thấp hơn quét vì rẻ hơn, nhưng không có lý do nào cho phép vô hạn. */
    @Test
    void connect_sixTimesInAMinute_isRateLimitedOnTheSixth() throws Exception {
        Workspace ws = newWorkspace("connect_rl");
        User member = newMember(ws, "member");

        for (int i = 1; i <= 5; i++) {
            mockMvc.perform(post(connectPath(ws)).with(csrf()).header("Authorization", bearerFor(member)))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post(connectPath(ws)).with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isTooManyRequests());
    }

    // ------------------------------------------------------------------------------------------
    // Callback
    // ------------------------------------------------------------------------------------------

    private String extractState(Workspace ws, User member) throws Exception {
        String raw = mockMvc.perform(post(connectPath(ws)).with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String url = (String) objectMapper.readValue(raw, Map.class).get("authorizationUrl");
        Matcher m = Pattern.compile("state=([^&]+)").matcher(url);
        assertTrue(m.find());
        return m.group(1);
    }

    @Test
    void callback_withAValidCodeAndState_persistsAnEncryptedTokenAndRedirectsAsConnected() throws Exception {
        Workspace ws = newWorkspace("cb_ok");
        User member = newMember(ws, "member");
        String state = extractState(ws, member);

        mockMvc.perform(get("/api/v1/integrations/google/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", state))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("status=connected")));

        var token = integrationTokenRepository.findByWorkspaceIdAndUserIdAndProvider(ws.getId(), member.getId(), "google");
        assertTrue(token.isPresent());
        assertEquals("access-1", tokenEncryptionService.decryptToken(token.get().getAccessToken()));
        assertEquals("refresh-1", tokenEncryptionService.decryptToken(token.get().getRefreshToken()));
        assertEquals("drive-user@example.com", token.get().getAccountEmail());
    }

    @Test
    void callback_calledTwice_upsertsInPlaceInsteadOfDuplicating() throws Exception {
        Workspace ws = newWorkspace("cb_upsert");
        User member = newMember(ws, "member");

        String state1 = extractState(ws, member);
        mockMvc.perform(get("/api/v1/integrations/google/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", state1))
                .andExpect(status().isFound());
        String firstId = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(ws.getId(), member.getId(), "google").get().getId();

        String state2 = extractState(ws, member);
        mockMvc.perform(get("/api/v1/integrations/google/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", state2))
                .andExpect(status().isFound());

        var rows = integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId());
        assertEquals(1, rows.size(), "kết nối lại phải SỬA dòng cũ, không đẻ thêm dòng");
        assertEquals(firstId, rows.get(0).getId());
    }

    @Test
    void callback_withATamperedState_isRejectedAndPersistsNothing() throws Exception {
        Workspace ws = newWorkspace("cb_tampered");
        User member = newMember(ws, "member");
        String state = extractState(ws, member);
        String tamperedState = state.substring(0, state.length() - 2) + "xx";

        mockMvc.perform(get("/api/v1/integrations/google/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", tamperedState))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("status=error")));

        assertTrue(integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId()).isEmpty());
    }

    /** State hợp lệ (chữ ký đúng, chưa hết hạn) nhưng KÝ CHO NGƯỜI KHÁC — state-fixation. */
    @Test
    void callback_withAValidStateSignedForADifferentUser_isRejected() throws Exception {
        Workspace ws = newWorkspace("cb_wronguser");
        User owner = newMember(ws, "owner");
        User attacker = newMember(ws, "attacker");
        String stateForOwner = extractState(ws, owner);

        mockMvc.perform(get("/api/v1/integrations/google/callback")
                        .header("Authorization", bearerFor(attacker)) // attacker's own session
                        .param("code", "valid-code").param("state", stateForOwner))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("status=error")));

        assertTrue(integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), attacker.getId()).isEmpty());
        assertTrue(integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), owner.getId()).isEmpty());
    }

    @Test
    void callback_withAnAccessDeniedError_redirectsAsCancelled_notAsAnError() throws Exception {
        Workspace ws = newWorkspace("cb_cancel");
        User member = newMember(ws, "member");

        mockMvc.perform(get("/api/v1/integrations/google/callback")
                        .header("Authorization", bearerFor(member))
                        .param("error", "access_denied"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("status=cancelled")));
    }

    @Test
    void callback_whenGoogleRejectsTheCodeExchange_redirectsAsError_persistsNothing() throws Exception {
        Workspace ws = newWorkspace("cb_exchfail");
        User member = newMember(ws, "member");
        String state = extractState(ws, member);

        mockMvc.perform(get("/api/v1/integrations/google/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "bad-code").param("state", state))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("status=error")));

        assertTrue(integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId()).isEmpty());
    }

    // ------------------------------------------------------------------------------------------
    // Scan (đường thật qua CloudScannerImpl, không phải FakeCloudScanner)
    // ------------------------------------------------------------------------------------------

    private void connectGoogle(Workspace ws, User member) throws Exception {
        String state = extractState(ws, member);
        mockMvc.perform(get("/api/v1/integrations/google/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", state))
                .andExpect(status().isFound());
    }

    @Test
    void scan_withAConnectedAccount_callsRealDriveApi_flattensSubfoldersOut_andCreatesTasks() throws Exception {
        Workspace ws = newWorkspace("scan_real");
        User member = newMember(ws, "member");
        connectGoogle(ws, member);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cloudLink\":\"https://drive.google.com/drive/folders/folder-ok\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("google"))
                // 3 hàng trả về gồm 1 thư mục con — mô hình PHẲNG lọc nó ra, còn lại 2 file thật.
                .andExpect(jsonPath("$.filesFound").value(2));

        var titles = taskRepository.findAll().stream().map(t -> t.getTitle()).toList();
        assertTrue(titles.contains("shot_001.mp4"), titles.toString());
        assertFalse(titles.contains("sub"), "thư mục con phải bị lọc, không tạo task cho nó: " + titles);
    }

    @Test
    void scan_aFolderWithMoreFilesThanTheCap_isRejectedWithoutCreatingAnyTask() throws Exception {
        Workspace ws = newWorkspace("scan_cap");
        User member = newMember(ws, "member");
        connectGoogle(ws, member);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cloudLink\":\"https://drive.google.com/drive/folders/folder-too-many\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1262));
    }

    @Test
    void scan_aLinkThatIsNotAFolder_isRejectedAsFormatInvalid_not404() throws Exception {
        Workspace ws = newWorkspace("scan_badfmt");
        User member = newMember(ws, "member");
        connectGoogle(ws, member);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        // Nhận ra provider google (chứa "drive.google.com") nhưng KHÔNG phải link thư mục.
                        .content("{\"cloudLink\":\"https://drive.google.com/file/d/abc123/view\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1261));
    }

    /** Chưa nối tích hợp ⇒ Drive API v3 không có truy cập nặc danh, nói rõ chưa cấu hình thay vì 401 mù mờ. */
    @Test
    void scan_googleDriveWithoutAnyConnectedAccount_isRejectedClearly() throws Exception {
        Workspace ws = newWorkspace("scan_noauth");
        User member = newMember(ws, "member");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cloudLink\":\"https://drive.google.com/drive/folders/folder-ok\"}"))
                .andExpect(status().isNotImplemented())
                .andExpect(jsonPath("$.code").value(1258));
    }

    // ------------------------------------------------------------------------------------------
    // Refresh
    // ------------------------------------------------------------------------------------------

    @Test
    void scan_withAnExpiredAccessTokenButAValidRefreshToken_transparentlyRefreshesAndSucceeds() throws Exception {
        Workspace ws = newWorkspace("scan_refresh");
        User member = newMember(ws, "member");
        connectGoogle(ws, member);

        var token = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(ws.getId(), member.getId(), "google").orElseThrow();
        token.setExpiresAt(java.time.LocalDateTime.now().minusMinutes(1));
        token.setAccessToken(tokenEncryptionService.encryptToken("stale-access-token"));
        integrationTokenRepository.save(token);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cloudLink\":\"https://drive.google.com/drive/folders/folder-ok\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filesFound").value(2));

        var refreshed = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(ws.getId(), member.getId(), "google").orElseThrow();
        assertEquals("access-refreshed", tokenEncryptionService.decryptToken(refreshed.getAccessToken()));
        // Mock KHÔNG trả refresh_token mới ở lượt refresh — cái cũ phải được GIỮ NGUYÊN.
        assertEquals("refresh-1", tokenEncryptionService.decryptToken(refreshed.getRefreshToken()));
        assertTrue(refreshed.getExpiresAt().isAfter(java.time.LocalDateTime.now()));
    }

    // ------------------------------------------------------------------------------------------
    // Revoke
    // ------------------------------------------------------------------------------------------

    @Test
    void deleteIntegration_callsGoogleRevoke_thenRemovesTheLocalRow() throws Exception {
        Workspace ws = newWorkspace("revoke_ok");
        User member = newMember(ws, "member");
        connectGoogle(ws, member);
        int before = revokeCallCount.get();

        mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/integrations/google")
                        .with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isNoContent());

        assertEquals(before + 1, revokeCallCount.get(), "phải gọi thật endpoint /revoke của Google");
        assertTrue(integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId()).isEmpty());
    }
}
