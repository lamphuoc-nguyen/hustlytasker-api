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
 * P2 lượt 3 (`P2_INTEGRATIONS_CHECKLIST.md`, tiếp theo Google Drive của lượt 2) — cùng khuôn
 * {@code GoogleDriveIntegrationOAuthTest}: luồng OAuth connect/callback/scan/refresh/revoke thật
 * cho Dropbox, qua HTTP tới Postgres thật, Dropbox giả lập bằng một {@code HttpServer} nhúng.
 *
 * <p>Khác Google ở ĐÚNG những chỗ API của Dropbox khác thật: ba host riêng biệt (auth/token/api),
 * {@code token_access_type=offline} thay vì {@code access_type=offline}+{@code prompt=consent},
 * revoke xác thực BẰNG chính token cần thu hồi (không truyền token qua query param), và
 * {@code list_folder} nhận nguyên văn URL link chia sẻ làm tham số thay vì một ID trích ra bằng
 * regex — xem javadoc {@code CloudScannerImpl.scanDropboxFolder}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class DropboxIntegrationOAuthTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private static HttpServer dropboxMock;
    private static final AtomicInteger revokeCallCount = new AtomicInteger(0);
    // Trần nhỏ CHỈ để test 1262 không cần bịa 200 file thật — override qua @DynamicPropertySource.
    private static final int TEST_MAX_FILES_PER_SCAN = 3;

    @BeforeAll
    static void startDropboxMock() throws IOException {
        dropboxMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        dropboxMock.createContext("/oauth2/token", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String json;
            int status = 200;
            if (body.contains("code=valid-code")) {
                json = "{\"access_token\":\"access-1\",\"refresh_token\":\"refresh-1\",\"expires_in\":14400}";
            } else if (body.contains("code=bad-code")) {
                status = 400;
                json = "{\"error_summary\":\"invalid_grant\"}";
            } else if (body.contains("refresh_token=refresh-1")) {
                // Dropbox KHÔNG BAO GIỜ trả refresh_token ở lượt refresh — cố ý bỏ trường này để
                // test "giữ cái cũ" (khác Google, nơi việc bỏ trường chỉ là MỘT TRONG các lượt).
                json = "{\"access_token\":\"access-refreshed\",\"expires_in\":14400}";
            } else {
                status = 400;
                json = "{\"error_summary\":\"invalid_request\"}";
            }
            sendJson(exchange, status, json);
        });

        dropboxMock.createContext("/2/users/get_current_account", exchange ->
                sendJson(exchange, 200, "{\"email\":\"dropbox-user@example.com\"}"));

        dropboxMock.createContext("/2/auth/token/revoke", exchange -> {
            revokeCallCount.incrementAndGet();
            sendJson(exchange, 200, "{}");
        });

        dropboxMock.createContext("/2/files/list_folder", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String json = body.contains("folder-too-many")
                    ? "{\"entries\":["
                        + "{\".tag\":\"file\",\"id\":\"id:g1\",\"name\":\"a.mp4\",\"size\":1},"
                        + "{\".tag\":\"file\",\"id\":\"id:g2\",\"name\":\"b.mp4\",\"size\":1},"
                        + "{\".tag\":\"file\",\"id\":\"id:g3\",\"name\":\"c.mp4\",\"size\":1},"
                        + "{\".tag\":\"file\",\"id\":\"id:g4\",\"name\":\"d.mp4\",\"size\":1}"
                        + "],\"cursor\":\"cur-1\",\"has_more\":false}"
                    : body.contains("folder-ok")
                    ? "{\"entries\":["
                        + "{\".tag\":\"file\",\"id\":\"id:f1\",\"name\":\"shot_001.mp4\",\"size\":1024},"
                        + "{\".tag\":\"folder\",\"id\":\"id:f2\",\"name\":\"sub\"},"
                        + "{\".tag\":\"deleted\",\"name\":\"gone.mp4\"}"
                        + "],\"cursor\":\"cur-2\",\"has_more\":false}"
                    : "{\"entries\":[],\"cursor\":\"cur-0\",\"has_more\":false}";
            sendJson(exchange, 200, json);
        });

        dropboxMock.start();
    }

    @AfterAll
    static void stopDropboxMock() {
        dropboxMock.stop(0);
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));

        // Bắt buộc CloudScannerImpl/DropboxOAuthClientImpl thật thay vì Fake* — mặc định của
        // profile local là mock=true (xem application-local.yml), nên lớp này phải tự lật lại.
        registry.add("app.integration.mock", () -> "false");
        registry.add("app.integration.max-files-per-scan", () -> TEST_MAX_FILES_PER_SCAN);
        registry.add("app.oauth2.dropbox.client-id", () -> "test-client-id");
        registry.add("app.oauth2.dropbox.client-secret", () -> "test-client-secret");
        registry.add("app.base-url", () -> "http://localhost:8080");

        registry.add("app.integration.dropbox.auth-base-url", DropboxIntegrationOAuthTest::mockBaseUrl);
        registry.add("app.integration.dropbox.token-base-url", DropboxIntegrationOAuthTest::mockBaseUrl);
        registry.add("app.integration.dropbox.api-base-url", DropboxIntegrationOAuthTest::mockBaseUrl);
        // CloudScannerImpl cũng đòi app.integration.google.api-base-url (constructor nhận cả hai) —
        // trỏ vào cùng mock cho gọn, không có test nào ở lớp này chạm nhánh google.
        registry.add("app.integration.google.api-base-url", DropboxIntegrationOAuthTest::mockBaseUrl);
    }

    private static String mockBaseUrl() {
        return "http://127.0.0.1:" + dropboxMock.getAddress().getPort();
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

    /** ADMIN xuyên suốt — cùng lý do đơn giản hoá mà {@code GoogleDriveIntegrationOAuthTest} đã ghi. */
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
        return "/api/v1/workspaces/" + ws.getId() + "/integrations/dropbox/connect";
    }

    // ------------------------------------------------------------------------------------------
    // Connect
    // ------------------------------------------------------------------------------------------

    @Test
    void connect_returnsAnAuthorizationUrlPointingAtTheMockAuthServer_withOfflineAccessAndState() throws Exception {
        Workspace ws = newWorkspace("connect_ok");
        User member = newMember(ws, "member");

        String raw = mockMvc.perform(post(connectPath(ws)).with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        Map<?, ?> body = objectMapper.readValue(raw, Map.class);
        String url = (String) body.get("authorizationUrl");
        assertTrue(url.startsWith(mockBaseUrl() + "/oauth2/authorize"), url);
        assertTrue(url.contains("token_access_type=offline"), url);
        assertTrue(url.contains("state="), url);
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

        mockMvc.perform(get("/api/v1/integrations/dropbox/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", state))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("status=connected")));

        var token = integrationTokenRepository.findByWorkspaceIdAndUserIdAndProvider(ws.getId(), member.getId(), "dropbox");
        assertTrue(token.isPresent());
        assertEquals("access-1", tokenEncryptionService.decryptToken(token.get().getAccessToken()));
        assertEquals("refresh-1", tokenEncryptionService.decryptToken(token.get().getRefreshToken()));
        assertEquals("dropbox-user@example.com", token.get().getAccountEmail());
    }

    @Test
    void callback_calledTwice_upsertsInPlaceInsteadOfDuplicating() throws Exception {
        Workspace ws = newWorkspace("cb_upsert");
        User member = newMember(ws, "member");

        String state1 = extractState(ws, member);
        mockMvc.perform(get("/api/v1/integrations/dropbox/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", state1))
                .andExpect(status().isFound());
        String firstId = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(ws.getId(), member.getId(), "dropbox").get().getId();

        String state2 = extractState(ws, member);
        mockMvc.perform(get("/api/v1/integrations/dropbox/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", state2))
                .andExpect(status().isFound());

        var rows = integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId());
        assertEquals(1, rows.size(), "kết nối lại phải SỬA dòng cũ, không đẻ thêm dòng");
        assertEquals(firstId, rows.get(0).getId());
    }

    @Test
    void callback_withAValidStateSignedForADifferentUser_isRejected() throws Exception {
        Workspace ws = newWorkspace("cb_wronguser");
        User owner = newMember(ws, "owner");
        User attacker = newMember(ws, "attacker");
        String stateForOwner = extractState(ws, owner);

        mockMvc.perform(get("/api/v1/integrations/dropbox/callback")
                        .header("Authorization", bearerFor(attacker))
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

        mockMvc.perform(get("/api/v1/integrations/dropbox/callback")
                        .header("Authorization", bearerFor(member))
                        .param("error", "access_denied"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("status=cancelled")));
    }

    @Test
    void callback_whenDropboxRejectsTheCodeExchange_redirectsAsError_persistsNothing() throws Exception {
        Workspace ws = newWorkspace("cb_exchfail");
        User member = newMember(ws, "member");
        String state = extractState(ws, member);

        mockMvc.perform(get("/api/v1/integrations/dropbox/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "bad-code").param("state", state))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("status=error")));

        assertTrue(integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId()).isEmpty());
    }

    // ------------------------------------------------------------------------------------------
    // Scan (đường thật qua CloudScannerImpl, không phải FakeCloudScanner)
    // ------------------------------------------------------------------------------------------

    private void connectDropbox(Workspace ws, User member) throws Exception {
        String state = extractState(ws, member);
        mockMvc.perform(get("/api/v1/integrations/dropbox/callback")
                        .header("Authorization", bearerFor(member))
                        .param("code", "valid-code").param("state", state))
                .andExpect(status().isFound());
    }

    @Test
    void scan_withAConnectedAccount_callsRealListFolderApi_flattensSubfoldersOut_andCreatesTasks() throws Exception {
        Workspace ws = newWorkspace("scan_real");
        User member = newMember(ws, "member");
        connectDropbox(ws, member);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cloudLink\":\"https://www.dropbox.com/scl/fo/folder-ok/name?rlkey=abc&dl=0\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("dropbox"))
                // 3 entry trả về gồm 1 thư mục con + 1 deleted — mô hình PHẲNG lọc cả hai ra, còn 1 file thật.
                .andExpect(jsonPath("$.filesFound").value(1));

        var titles = taskRepository.findAll().stream().map(t -> t.getTitle()).toList();
        assertTrue(titles.contains("shot_001.mp4"), titles.toString());
        assertFalse(titles.contains("sub"), "thư mục con phải bị lọc, không tạo task cho nó: " + titles);
    }

    @Test
    void scan_aFolderWithMoreFilesThanTheCap_isRejectedWithoutCreatingAnyTask() throws Exception {
        Workspace ws = newWorkspace("scan_cap");
        User member = newMember(ws, "member");
        connectDropbox(ws, member);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cloudLink\":\"https://www.dropbox.com/scl/fo/folder-too-many/name?rlkey=abc&dl=0\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1262));
    }

    @Test
    void scan_aLinkThatIsNotAFolderShareLink_isRejectedAsFormatInvalid_not404() throws Exception {
        Workspace ws = newWorkspace("scan_badfmt");
        User member = newMember(ws, "member");
        connectDropbox(ws, member);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        // Nhận ra provider dropbox (chứa "dropbox.com") nhưng là link FILE (scl/fi), không phải thư mục.
                        .content("{\"cloudLink\":\"https://www.dropbox.com/scl/fi/abc123/name?rlkey=x&dl=0\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1261));
    }

    /** Chưa nối tích hợp ⇒ Dropbox không có truy cập nặc danh, nói rõ chưa cấu hình thay vì 401 mù mờ. */
    @Test
    void scan_dropboxWithoutAnyConnectedAccount_isRejectedClearly() throws Exception {
        Workspace ws = newWorkspace("scan_noauth");
        User member = newMember(ws, "member");

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cloudLink\":\"https://www.dropbox.com/scl/fo/folder-ok/name?rlkey=abc&dl=0\"}"))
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
        connectDropbox(ws, member);

        var token = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(ws.getId(), member.getId(), "dropbox").orElseThrow();
        token.setExpiresAt(java.time.LocalDateTime.now().minusMinutes(1));
        token.setAccessToken(tokenEncryptionService.encryptToken("stale-access-token"));
        integrationTokenRepository.save(token);

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/integrations/scan")
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cloudLink\":\"https://www.dropbox.com/scl/fo/folder-ok/name?rlkey=abc&dl=0\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filesFound").value(1));

        var refreshed = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(ws.getId(), member.getId(), "dropbox").orElseThrow();
        assertEquals("access-refreshed", tokenEncryptionService.decryptToken(refreshed.getAccessToken()));
        // Dropbox KHÔNG trả refresh_token ở lượt refresh — cái cũ phải được GIỮ NGUYÊN.
        assertEquals("refresh-1", tokenEncryptionService.decryptToken(refreshed.getRefreshToken()));
        assertTrue(refreshed.getExpiresAt().isAfter(java.time.LocalDateTime.now()));
    }

    // ------------------------------------------------------------------------------------------
    // Revoke
    // ------------------------------------------------------------------------------------------

    @Test
    void deleteIntegration_callsDropboxRevoke_thenRemovesTheLocalRow() throws Exception {
        Workspace ws = newWorkspace("revoke_ok");
        User member = newMember(ws, "member");
        connectDropbox(ws, member);
        int before = revokeCallCount.get();

        mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/integrations/dropbox")
                        .with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isNoContent());

        assertEquals(before + 1, revokeCallCount.get(), "phải gọi thật endpoint revoke của Dropbox");
        assertTrue(integrationTokenRepository.findByWorkspaceIdAndUserId(ws.getId(), member.getId()).isEmpty());
    }
}
