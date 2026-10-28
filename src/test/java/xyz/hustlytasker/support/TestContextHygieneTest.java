package xyz.hustlytasker.support;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * N68 (D-CI-8) — chặn tái phát: test tích hợp mới không được lặng lẽ đẻ thêm Spring context hay container.
 *
 * <p>Mỗi {@code @MockitoBean}, {@code @DynamicPropertySource}, {@code @TestPropertySource}, {@code @SpringBootTest(...)} riêng,
 * {@code @TestConfiguration} lồng hay {@code @DirtiesContext} ở một lớp test là thêm một context (dựng lại ~10–20 s, thêm
 * pool connection); một container riêng là quay lại đúng thứ làm CI mất 2 giờ (CI_SPEED_CHECKLIST.md §2.7). Cần thì dùng
 * lớp cha trong {@code support} (cả nhóm chung một context) hoặc thêm tên lớp vào allowlist dưới đây KÈM lý do.
 *
 * <p>Quét mã nguồn {@code src/test/java} (bỏ comment), ngoài package {@code support}.
 */
class TestContextHygieneTest {

    private static final Path TEST_ROOT = Path.of("src", "test", "java");

    /** Annotation viết gọn hoặc đầy đủ package ({@code @org.springframework...MockitoBean} — C3 gặp đúng hai lớp như vậy). */
    private static final String FQ = "@(?:[\\w.]+\\.)?";

    /** Quy tắc → allowlist (tên lớp → lý do). */
    private static final Map<String, Rule> RULES = Map.of(
            // Map.ofEntries: Map.of stops at 10 pairs (the 11th entry, V99, came with the invoice editor).
            "container riêng", new Rule(Pattern.compile("\\b(PostgreSQLContainer|GenericContainer)\\b"), Map.ofEntries(
                    Map.entry("ScheduledJobLockIntegrationTest", "JDBC trần, kiểm pg_locks toàn DB — cần Postgres riêng"),
                    // Test migration (Flyway + JDBC, không Spring): migrate tới một phiên bản CŨ, ghi dữ liệu kiểu cũ, rồi
                    // migrate tiếp — DB chung đã ở phiên bản mới nhất nên không dùng được.
                    Map.entry("PayrollPeriodLegacyMigrationIntegrationTest", "V80–V83 trên dữ liệu trước V80"),
                    Map.entry("AutomationSwitchesDefaultOffMigrationIntegrationTest", "V70 trên workspace có sẵn"),
                    Map.entry("SwitchOnSinceAndLegacySendsMigrationIntegrationTest", "V75 trên công tắc + task cũ"),
                    Map.entry("InvoicePayrollPeriodMigrationIntegrationTest", "V85 trên hoá đơn và kỳ lương trước chuyển đổi"),
                    Map.entry("LegacyDataDropMigrationIntegrationTest", "V86 kiểm chứng xoá bảng cũ trên schema trước V86"),
                    Map.entry("TaskUpdatedAtMigrationChainIntegrationTest", "Chuỗi V62 đến mới nhất giữ updatedAt, cần schema cũ"),
                    Map.entry("ProjectWorkspaceMigrationIntegrationTest", "V89 đến V91 và phục hồi snapshot, cần schema trước chuyển đổi"),
                    Map.entry("WorkspaceClientMembershipMigrationIntegrationTest", "V97 to V98 navigation membership and replay against prior schema"),
                    Map.entry("TaskBackfillKeepsUpdatedAtMigrationIntegrationTest", "V63/V64/V72 giữ updatedAt của task cũ"),
                    Map.entry("DeadlineTimeZoneMigrationIntegrationTest",
                            "V101 to V103 deadline conversion on Vietnam wall-time rows, replay of the script, fresh chain"),
                    Map.entry("InvoiceEditorMigrationIntegrationTest",
                            "V98 to V99 invoice editor columns on issued invoices, replay of the script, fresh chain"),
                    Map.entry("InvoiceLegacyPresentationMigrationIntegrationTest",
                            "V100 on legacy-app invoices: legacy schema without Flyway history (cutover chain) and a V99 database"))),
            "@DynamicPropertySource", new Rule(Pattern.compile(FQ + "DynamicPropertySource\\b"), Map.of(
                    "OAuth2LoginIntegrationTest", "client-id/secret Google OAuth2",
                    "DropboxIntegrationOAuthTest", "URL giả của Dropbox + app.integration.mock=false",
                    "GoogleDriveIntegrationOAuthTest", "URL giả của Google + app.integration.mock=false",
                    "McpEndpointIntegrationTest", "trần gọi MCP riêng (ghim rate limit)",
                    "McpWriteToolsIntegrationTest", "trần ghi MCP riêng (ghim rate limit)",
                    "SchemaEntityAlignmentTest", "ddl-auto=validate")),
            "@TestPropertySource", new Rule(Pattern.compile(FQ + "TestPropertySource\\b"), Map.of(
                    "NotificationSchedulerIntegrationTest", "digest-batch-size=2 để ghim phân lô")),
            "@SpringBootTest(...) riêng", new Rule(Pattern.compile(FQ + "SpringBootTest\\s*\\("), Map.of(
                    "AuthIntegrationTest", "RANDOM_PORT (server thật)",
                    "AuthSecurityIntegrationTest", "RANDOM_PORT (server thật)",
                    "SchedulerPoolIntegrationTest", "bật lại app.scheduling.enabled để ghim TaskScheduler")),
            "@TestConfiguration lồng", new Rule(Pattern.compile(FQ + "TestConfiguration\\b"), Map.of(
                    "AuthIntegrationTest", "bean test riêng",
                    "McpEndpointIntegrationTest", "tool MCP giả")),
            "@MockitoBean/@MockitoSpyBean ở lớp con", new Rule(Pattern.compile(FQ + "Mockito(Spy)?Bean\\b"), Map.of(
                    "ScheduledJobLockWiringIntegrationTest", "spy ScheduledJobLock ghi tên khoá",
                    "StaffNoticesIntegrationTest", "spy NotificationEmailGate thật, ép hỏng cho một người nhận (11-G3)")),
            "@DirtiesContext", new Rule(Pattern.compile(FQ + "DirtiesContext\\b"), Map.of()),
            // 2026-10-13: @AutoConfigureMockMvc(print = NONE) trên 3 lớp auth = một context riêng mà không ai định thế.
            "@AutoConfigureMockMvc(...) riêng", new Rule(Pattern.compile(FQ + "AutoConfigureMockMvc\\s*\\("), Map.of()));

    private static final Pattern SPRING_TEST = Pattern.compile(FQ + "(Autowired|SpringBootTest)\\b");
    private static final Pattern EXTENDS_SHARED_PARENT = Pattern.compile("\\bextends Abstract\\w*IntegrationTest\\b");

    private static Map<String, String> sources;

    @BeforeAll
    static void readSources() throws IOException {
        sources = new TreeMap<>();
        try (Stream<Path> files = Files.walk(TEST_ROOT)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (TEST_ROOT.relativize(file).toString().replace('\\', '/').contains("/support/")) {
                    continue;
                }
                String name = file.getFileName().toString().replace(".java", "");
                sources.put(name, stripComments(Files.readString(file, StandardCharsets.UTF_8)));
            }
        }
    }

    static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
    }

    @Test
    void noTestClassAddsAContextOrContainerOutsideTheAllowlist() {
        List<String> violations = new ArrayList<>();
        RULES.forEach((ruleName, rule) -> sources.forEach((cls, src) -> {
            if (rule.pattern().matcher(src).find() && !rule.allowed().containsKey(cls)) {
                violations.add(ruleName + ": " + cls);
            }
        }));
        assertEquals(List.of(), violations.stream().sorted().toList(),
                "Dùng lớp cha trong xyz.hustlytasker.support, hoặc thêm vào allowlist của TestContextHygieneTest kèm lý do");
    }

    @Test
    void everySpringTestExtendsASharedParent() {
        List<String> strays = sources.entrySet().stream()
                .filter(e -> SPRING_TEST.matcher(e.getValue()).find())
                .filter(e -> !EXTENDS_SHARED_PARENT.matcher(e.getValue()).find())
                .map(Map.Entry::getKey)
                .toList();
        assertEquals(List.of(), strays, "test Spring phải extends một lớp cha trong xyz.hustlytasker.support");
    }

    @Test
    void theAllowlistHasNoStaleEntries() {
        List<String> stale = new ArrayList<>();
        RULES.forEach((ruleName, rule) -> rule.allowed().keySet().forEach(cls -> {
            String src = sources.get(cls);
            if (src == null || !rule.pattern().matcher(src).find()) {
                stale.add(ruleName + ": " + cls);
            }
        }));
        assertEquals(List.of(), stale.stream().sorted().toList(), "allowlist còn tên lớp không còn cần ngoại lệ — gỡ đi");
    }

    private record Rule(Pattern pattern, Map<String, String> allowed) {
    }
}
