package xyz.hustlytasker.mcp;

import com.jayway.jsonpath.JsonPath;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpCaller;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpToolInvoker;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BG7 F4 (Q-BG7-3, chủ dự án 2026-09-27: "no frame io") — {@code framePassword}, {@code frameUsername}, {@code frameNote} không
 * bao giờ ra qua MCP, kể cả khi app vẫn trả cho người gọi (admin, người nhận task): kết quả tool đi vào ngữ cảnh của AI và tới nhà
 * cung cấp mô hình. App không đổi — {@code TaskFrameCredentialMaskingIntegrationTest} vẫn ghim đường REST.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class McpFrameFieldsIntegrationTest {

    static final List<String> FRAME_FIELDS = List.of("framePassword", "frameUsername", "frameNote");

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("app.mcp.calls-per-minute", () -> 1000);
        registry.add("app.mcp.writes-per-minute", () -> 1000);
    }

    @MockitoBean JavaMailSender javaMailSender;

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired McpAccessTokenRepository tokenRepository;
    @Autowired McpToolInvoker invoker;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    Profile profile;
    Workspace ws;
    User admin;
    User member;
    Token adminToken;
    Token memberToken;
    Task mine;
    Task open;
    String tag;

    @BeforeEach
    void seed() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        profile = profileRepository.save(Profile.builder().name("f4_p_" + tag).build());
        ws = workspaceRepository.save(Workspace.builder().name("f4_ws_" + tag).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).cycleMonth(9).cycleYear(2026).build());
        admin = user("f4_adm_" + tag);
        member = user("f4_mem_" + tag);
        grant(admin, ProfileRole.ADMIN);
        grant(member, ProfileRole.USER);
        join(admin, WorkspaceRole.ADMIN);
        xyz.hustlytasker.support.TestAccess.grant(jdbc, ws.getId(), admin.getId(), "VIEW_MONEY");
        join(member, WorkspaceRole.MEMBER);
        adminToken = token(admin);
        memberToken = token(member);
        mine = task(member.getId(), TaskStatusCatalog.ASSIGNED, "Mine " + tag);
        open = task(null, TaskStatusCatalog.WAITING_FOR_ASSIGN, "Open " + tag);
    }

    @AfterEach
    void restore() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void getTaskHidesFrameFieldsEvenFromAnAdminAndKeepsTheRest() throws Exception {
        String body = call(adminToken.value, "get_task", Map.of("taskId", mine.getId()));
        assertNoFrameFields(body);
        Map<String, Object> task = structured(body);
        assertEquals("Mine " + tag, task.get("title"));
        assertEquals(0, ((Number) task.get("version")).intValue());
        assertEquals(0, new BigDecimal("1234567.89").compareTo(new BigDecimal(String.valueOf(task.get("value")))), String.valueOf(task.get("value")));
    }

    @Test
    void claimTaskHidesFrameFieldsFromTheNewAssignee() throws Exception {
        String body = call(memberToken.value, "claim_task", Map.of("taskId", open.getId(), "version", 0));
        assertNoFrameFields(body);
        assertEquals(member.getId(), structured(body).get("assigneeId"));
    }

    @Test
    void updateTaskStatusHidesFrameFieldsFromTheAssignee() throws Exception {
        String body = call(memberToken.value, "update_task_status",
                Map.of("taskId", mine.getId(), "status", TaskStatusCatalog.IN_PROGRESS, "version", 0));
        assertNoFrameFields(body);
        assertEquals(TaskStatusCatalog.IN_PROGRESS, structured(body).get("status"));
    }

    /** Gỡ ở tầng invoker, mọi độ sâu, cả {@code structuredContent} lẫn bản text — tool sau này trả task lồng trong list/map cũng được che. */
    @Test
    void theInvokerStripsFrameFieldsAtAnyDepthFromBothOutputs() {
        TaskResponse leaked = TaskResponse.builder().id("t-" + tag).title("Nested " + tag)
                .framePassword(secret("pw")).frameUsername(secret("user")).frameNote(secret("note")).build();
        McpTool nested = new McpTool() {
            public String name() { return "test_nested"; }
            public String description() { return "test only"; }
            public Map<String, Object> inputSchema() { return Map.of("type", "object", "properties", Map.of()); }
            public boolean readOnly() { return true; }
            public Object call(McpCallContext context) {
                return Map.of("task", leaked, "items", List.of(leaked, Map.of("frameNote", secret("note"), "keep", "kept " + tag)));
            }
        };
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new CustomUserDetails(admin), null, List.of()));

        McpSchema.CallToolResult result = invoker.invoke(nested, context(admin, adminToken),
                new McpSchema.CallToolRequest("test_nested", Map.of()));

        assertEquals(Boolean.FALSE, result.isError());
        String structured = jsonMapper.writeValueAsString(result.structuredContent());
        String text = ((McpSchema.TextContent) result.content().get(0)).text();
        for (String json : List.of(structured, text)) {
            assertNoFrameFields(json);
            assertTrue(json.contains("Nested " + tag), json);
            assertTrue(json.contains("kept " + tag), json);
        }
    }

    /** Chiều vào đã sạch từ E: không tool nào nhận trường {@code frame*} ⇒ AI không ghi được mật khẩu. Ghim lại. */
    @Test
    void noToolTakesAFrameField() throws Exception {
        String body = rpc(adminToken.value, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        List<Map<String, Object>> properties = JsonPath.read(body, "$.result.tools[*].inputSchema.properties");
        assertFalse(properties.isEmpty());
        for (Map<String, Object> props : properties) {
            props.keySet().forEach(name -> assertFalse(name.toLowerCase().startsWith("frame"), name));
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private record Token(String value, String id) {
    }

    private String secret(String kind) {
        return "f4-" + kind + "-" + tag;
    }

    /** Không khoá {@code frame*} nào (kể cả giá trị null) và không lọt chuỗi bí mật nào, ở bất kỳ đâu trong JSON. */
    private void assertNoFrameFields(String json) {
        for (String field : FRAME_FIELDS) {
            assertTrue(JsonPath.<List<Object>>read(json, "$.." + field).isEmpty(), field + " lọt: " + json);
        }
        for (String kind : List.of("pw", "user", "note")) {
            assertFalse(json.contains(secret(kind)), kind + " lọt: " + json);
        }
    }

    private McpTransportContext context(User user, Token token) {
        return McpTransportContext.create(Map.of(McpCaller.ATTRIBUTE, new McpCaller(token.id, user.getId(), user.getUsername(),
                profile.getId(), McpTokenScope.READ_WRITE, LocalDateTime.now().plusDays(90))));
    }

    private User user(String username) {
        return userRepository.save(User.builder().username(username).email(username + "@example.com").displayName(username)
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private void grant(User user, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(role).build());
    }

    private void join(User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }

    private Task task(String assigneeId, String status, String title) {
        return taskRepository.save(Task.builder().title(title).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assigneeId).status(status).value(new BigDecimal("1234567.89"))
                .framePassword(secret("pw")).frameUsername(secret("user")).frameNote(secret("note"))
                .isArchived(false).version(0).build());
    }

    private Token token(User user) {
        String token = McpTokens.generate();
        McpAccessToken row = tokenRepository.save(McpAccessToken.builder().userId(user.getId()).profileId(profile.getId()).name("f4")
                .tokenHash(McpTokens.hash(token)).displayHint(McpTokens.displayHint(token)).scope(McpTokenScope.READ_WRITE)
                .sessionVersion(user.getSessionVersion()).createdAt(LocalDateTime.now().minusMinutes(1))
                .expiresAt(LocalDateTime.now().plusDays(90)).build());
        return new Token(token, row.getId());
    }

    private String rpc(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/mcp").header("Authorization", "Bearer " + token).content(body)
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", "application/json, text/event-stream"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** Lượt gọi phải thành công ({@code isError=false}) — test che trường chỉ có nghĩa khi tool thật sự trả task. */
    private String call(String token, String tool, Map<String, Object> arguments) throws Exception {
        String body = rpc(token, jsonMapper.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 9, "method", "tools/call",
                "params", Map.of("name", tool, "arguments", arguments))));
        assertEquals(List.of(false), JsonPath.read(body, "$..result.isError"), tool + " ⇒ " + body);
        return body;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> structured(String body) {
        Map<String, Object> root = jsonMapper.readValue(body, Map.class);
        return (Map<String, Object>) ((Map<String, Object>) root.get("result")).get("structuredContent");
    }
}
