package xyz.hustlytasker.portal;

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
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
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
import xyz.hustlytasker.tenant.scheduler.WorkspaceHardDeleteScheduler;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P7 Giai đoạn D — bốn đường mà Giai đoạn D tạo ra và <b>không tầng nào bên dưới kiểm được</b>.
 *
 * <p>Giai đoạn B đã chứng minh sáu câu truy vấn chạy đúng trên Postgres thật; Giai đoạn C đã chứng minh
 * guard, clamp, redact và ánh xạ ở tầng service. Cả hai đều gọi Java trực tiếp. Những thứ dưới đây chỉ tồn
 * tại khi có một request HTTP thật đi qua Spring MVC + Spring Security:
 *
 * <ol>
 *   <li><b>Bind {@code from}/{@code to}</b> — {@code @DateTimeFormat(ISO.DATE_TIME)}. Đây là chỗ ĐẦU TIÊN
 *       của cả repo bind tham số ngày ({@code grep DateTimeFormat} trên mọi {@code *Controller.java} trước
 *       P7: 0 kết quả), nên không có tiền lệ nào để dựa vào — và {@code P7-11} vừa cho thấy chuyện gì xảy
 *       ra khi mượn một khuôn không hợp ca của mình.</li>
 *   <li><b>{@code anyRequest().authenticated()}</b> thật sự chặn gọi ẩn danh.</li>
 *   <li><b>Guard hai trục qua HTTP</b>, và đúng vai — không mượn guard của nhau.</li>
 *   <li><b>Clamp đi xuyên tới tận JSON</b>, không bị {@code Pageable} resolver của Spring chen ngang.</li>
 * </ol>
 *
 * <p>Giai đoạn E sẽ phủ sâu hơn (IDOR đầy đủ, tổ hợp filter, trang vượt tổng). Ở đây là bốn đường mà
 * <b>chính Giai đoạn D đẻ ra</b> — rà theo mục G10, sau khi B và C đều để lọt một lỗi vì kế hoạch liệt kê
 * test theo thứ nó dự định làm chứ không theo thứ nó đã làm.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class AuditLogControllerIntegrationTest {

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

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private AuditLogService auditLogService;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceHardDeleteScheduler hardDeleteScheduler;

    // ---- (2) xác thực --------------------------------------------------------------------------------

    /**
     * Không token ⇒ không đọc được nhật ký audit. Kiểm cả SÁU route: một route bị bỏ quên khỏi chuỗi bảo
     * mật là loại lỗi F01 đã trả giá, và nó không lộ ra ở bất kỳ test tầng service nào.
     */
    @Test
    void everyRouteRejectsAnonymousCallers() throws Exception {
        Fixture f = newFixture();

        for (String path : new String[]{
                "/api/v1/workspaces/" + f.workspaceId + "/audit-logs",
                "/api/v1/workspaces/" + f.workspaceId + "/audit-logs/action-types",
                "/api/v1/workspaces/" + f.workspaceId + "/audit-logs/actors",
                "/api/v1/profiles/" + f.profileId + "/audit-logs",
                "/api/v1/profiles/" + f.profileId + "/audit-logs/action-types",
                "/api/v1/profiles/" + f.profileId + "/audit-logs/actors"}) {
            mockMvc.perform(get(path))
                    .andExpect(status().isUnauthorized());
        }
    }

    // ---- (3) guard hai trục --------------------------------------------------------------------------

    /** Thành viên thường của workspace (không ADMIN) bị chặn — đọc audit là quyền riêng. */
    @Test
    void aPlainWorkspaceMemberCannotReadTheAuditTrail() throws Exception {
        Fixture f = newFixture();
        User member = newUser();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(member.getId()).workspaceId(f.workspaceId).role(WorkspaceRole.MEMBER).build());

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden());
    }

    /**
     * Hai trục KHÔNG mượn guard của nhau: workspace-ADMIN không tự động đọc được nhật ký cấp profile.
     *
     * <p>Đây là assertion quan trọng nhất của nhóm guard. Nếu hai trục dùng chung guard thì trục profile —
     * thứ DUY NHẤT đọc được dòng {@code workspaceId = null} — sẽ mở cho bất kỳ ai là ADMIN của bất kỳ
     * workspace nào trong profile đó.
     */
    @Test
    void beingWorkspaceAdminDoesNotGrantProfileLevelAuditAccess() throws Exception {
        Fixture f = newFixture();

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isOk());

        // f.admin là ADMIN của workspace nhưng KHÔNG có ProfileAccess nào.
        mockMvc.perform(get("/api/v1/profiles/" + f.profileId + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isForbidden());
    }

    /** Và ngược lại: profile-ADMIN đọc được trục profile. */
    @Test
    void aProfileAdminCanReadTheProfileAxis() throws Exception {
        Fixture f = newFixture();
        User profileAdmin = newUser();
        grantProfileAccess(profileAdmin, f.profileId, ProfileRole.ADMIN);

        mockMvc.perform(get("/api/v1/profiles/" + f.profileId + "/audit-logs")
                        .header("Authorization", bearerFor(profileAdmin)))
                .andExpect(status().isOk());
    }

    // ---- (1) bind ngày -------------------------------------------------------------------------------

    /**
     * Rủi ro cao nhất của Giai đoạn D: {@code from}/{@code to} phải bind được từ chuỗi query ISO-8601, và
     * phải LỌC THẬT — không phải bind xong rồi bị bỏ qua.
     *
     * <p>Ba khẳng định, và khẳng định thứ ba mới là thứ chứng minh binding hoạt động: nếu Spring âm thầm
     * bind {@code null} (sai định dạng, thiếu annotation) thì cửa sổ "hoàn toàn ở quá khứ" vẫn trả về dòng,
     * và test đỏ. Một test chỉ kiểm "gọi được, 200 OK" sẽ xanh trong cả hai trường hợp.
     */
    @Test
    void isoDateTimeQueryParamsBindAndActuallyFilter() throws Exception {
        Fixture f = newFixture();
        auditLogService.record(f.workspaceId, f.profileId, f.admin.getId(),
                "crm.client_restored", "Client", "c-1");

        String base = "/api/v1/workspaces/" + f.workspaceId + "/audit-logs";
        String auth = bearerFor(f.admin);
        LocalDateTime now = LocalDateTime.now();

        mockMvc.perform(get(base).param("from", now.minusDays(1).toString())
                        .param("to", now.plusDays(1).toString())
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1));

        mockMvc.perform(get(base).param("to", now.minusDays(1).toString())
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));

        mockMvc.perform(get(base).param("from", now.plusDays(1).toString())
                        .param("to", now.plusDays(2).toString())
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    /** Chuỗi ngày rác ⇒ 400, không phải 500. Người gõ sai tham số không được thấy stack trace. */
    @Test
    void aMalformedDateParamGivesFourHundredNotFiveHundred() throws Exception {
        Fixture f = newFixture();

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .param("from", "hôm-qua")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isBadRequest());
    }

    // ---- (4) clamp xuyên tới JSON --------------------------------------------------------------------

    /**
     * {@code size} ngoài [1,100] bị KẸP chứ không lỗi, và con số hiện ra trong JSON phải là con số đã kẹp —
     * tức {@code Pageable} resolver của Spring (trần mặc định 2000) không chen vào giữa.
     */
    @Test
    void pageSizeIsClampedAllTheWayThroughToTheJsonResponse() throws Exception {
        Fixture f = newFixture();
        String base = "/api/v1/workspaces/" + f.workspaceId + "/audit-logs";
        String auth = bearerFor(f.admin);

        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(25));

        mockMvc.perform(get(base).param("size", "5000").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(100));

        mockMvc.perform(get(base).param("size", "0").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(1));

        mockMvc.perform(get(base).param("page", "-4").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.number").value(0));
    }

    // ---- hình dạng response --------------------------------------------------------------------------

    /**
     * {@code id} phải ra JSON dạng CHUỖI (msg#18). Một số nguyên ở đây sẽ "chạy" cho tới khi id vượt
     * {@code Number.MAX_SAFE_INTEGER} và JavaScript làm tròn nó, im lặng, nhiều năm sau.
     */
    @Test
    void theIdIsSerialisedAsAJsonStringNotANumber() throws Exception {
        Fixture f = newFixture();
        auditLogService.record(f.workspaceId, f.profileId, f.admin.getId(),
                "crm.client_restored", "Client", "c-1");

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].id").value(instanceOf(String.class)));
    }

    /**
     * Trục profile qua HTTP thấy dòng {@code workspaceId = null}; trục workspace thì không. Đây là
     * {@code P7-2} được ghim ở tầng cao nhất — cùng khẳng định mà Giai đoạn B đã ghim ở tầng truy vấn.
     */
    @Test
    void theProfileAxisExposesProfileLevelRowsThatTheWorkspaceAxisNeverShows() throws Exception {
        Fixture f = newFixture();
        User profileAdmin = newUser();
        grantProfileAccess(profileAdmin, f.profileId, ProfileRole.ADMIN);

        auditLogService.record(null, f.profileId, f.admin.getId(),
                "crm.share_link_created", "ClientShareLink", "link-1");
        auditLogService.record(f.workspaceId, f.profileId, f.admin.getId(),
                "finance.payment_recorded", "Payment", "pay-1");

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(jsonPath("$.data.content[*].action",
                        not(hasItem("crm.share_link_created"))))
                .andExpect(jsonPath("$.data.content[*].workspaceId", everyItem(not(nullValueString()))));

        mockMvc.perform(get("/api/v1/profiles/" + f.profileId + "/audit-logs")
                        .header("Authorization", bearerFor(profileAdmin)))
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.content[*].action", hasItem("crm.share_link_created")));
    }

    /** {@code action-types} và {@code actors} cũng phải trả JSON đúng hình dạng, không chỉ 200. */
    @Test
    void actionTypesAndActorsReturnTheirOwnShapes() throws Exception {
        Fixture f = newFixture();
        auditLogService.record(f.workspaceId, f.profileId, f.admin.getId(),
                "crm.client_restored", "Client", "c-1");
        String auth = bearerFor(f.admin);

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs/action-types")
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0]").value("crm.client_restored"));

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs/actors")
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(f.admin.getId()))
                .andExpect(jsonPath("$.data[0].username").value(f.admin.getUsername()));
    }

    // ---- E2 IDOR -------------------------------------------------------------------------------------

    /**
     * ADMIN của workspace A đọc nhật ký của workspace B ⇒ chặn. Đây là IDOR thật: kẻ gọi có quyền ADMIN
     * hợp lệ ở ĐÂU ĐÓ, chỉ là không phải ở đây — khác hẳn ca "member thường bị chặn".
     */
    @Test
    void anAdminOfOneWorkspaceCannotReadAnotherWorkspacesAuditTrail() throws Exception {
        Fixture mine = newFixture();
        Fixture other = newFixture();

        mockMvc.perform(get("/api/v1/workspaces/" + other.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(mine.admin)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/workspaces/" + other.workspaceId + "/audit-logs/action-types")
                        .header("Authorization", bearerFor(mine.admin)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/workspaces/" + other.workspaceId + "/audit-logs/actors")
                        .header("Authorization", bearerFor(mine.admin)))
                .andExpect(status().isForbidden());
    }

    /** Cùng chuyện đó ở trục profile: ADMIN của profile A không đọc được profile B. */
    @Test
    void anAdminOfOneProfileCannotReadAnotherProfilesAuditTrail() throws Exception {
        Fixture mine = newFixture();
        Fixture other = newFixture();
        User admin = newUser();
        grantProfileAccess(admin, mine.profileId, ProfileRole.ADMIN);

        mockMvc.perform(get("/api/v1/profiles/" + other.profileId + "/audit-logs")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isForbidden());
    }

    /**
     * Workspace/profile KHÔNG TỒN TẠI cũng trả 403, không phải 404.
     *
     * <p>Cùng lý do javadoc {@code WorkspaceAccessService} đã nêu: phân biệt "không có quyền" với "không
     * tồn tại" là để người ngoài dò được id nào có thật. Ghim ở đây vì P7 thêm hai họ route mới và quy
     * ước này phải áp cho cả hai.
     */
    @Test
    void anUnknownTenantIdIsIndistinguishableFromOneYouCannotAccess() throws Exception {
        Fixture f = newFixture();
        String ghost = UUID.randomUUID().toString();

        mockMvc.perform(get("/api/v1/workspaces/" + ghost + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/profiles/" + ghost + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isForbidden());
    }

    // ---- E3 phân quyền theo vai ----------------------------------------------------------------------

    /** OWNER đọc được — msg#7 ghi rõ "workspaceRole OWNER hoặc ADMIN", không chỉ ADMIN. */
    @Test
    void aWorkspaceOwnerCanReadTheAuditTrailToo() throws Exception {
        Fixture f = newFixture();
        User owner = newUser();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(owner.getId()).workspaceId(f.workspaceId).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());
    }

    /** Trục profile: USER bị chặn, OWNER qua. */
    @Test
    void onTheProfileAxisUserIsBlockedAndOwnerPasses() throws Exception {
        Fixture f = newFixture();
        User plain = newUser();
        User owner = newUser();
        grantProfileAccess(plain, f.profileId, ProfileRole.USER);
        grantProfileAccess(owner, f.profileId, ProfileRole.OWNER);

        mockMvc.perform(get("/api/v1/profiles/" + f.profileId + "/audit-logs")
                        .header("Authorization", bearerFor(plain)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/profiles/" + f.profileId + "/audit-logs")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());
    }

    // ---- E4 phân trang -------------------------------------------------------------------------------

    /** Trang vượt quá tổng ⇒ danh sách rỗng nhưng vẫn 200 và vẫn nói đúng tổng, không phải 500. */
    @Test
    void aPageBeyondTheEndIsEmptyButStillReportsTheRealTotal() throws Exception {
        Fixture f = newFixture();
        auditLogService.record(f.workspaceId, f.profileId, f.admin.getId(),
                "crm.client_restored", "Client", "c-1");

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .param("page", "999")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isEmpty())
                .andExpect(jsonPath("$.data.totalElements").value(1));
    }

    /** Phân trang thật: 3 dòng, size 2 ⇒ trang 0 có 2, trang 1 có 1, totalPages 2. */
    @Test
    void paginationSplitsRowsAcrossPagesWithTheClampedSize() throws Exception {
        Fixture f = newFixture();
        for (int i = 0; i < 3; i++) {
            auditLogService.record(f.workspaceId, f.profileId, f.admin.getId(),
                    "crm.client_restored", "Client", "c-" + i);
        }
        String base = "/api/v1/workspaces/" + f.workspaceId + "/audit-logs";
        String auth = bearerFor(f.admin);

        mockMvc.perform(get(base).param("size", "2").header("Authorization", auth))
                .andExpect(jsonPath("$.data.content.length()").value(2))
                .andExpect(jsonPath("$.data.totalPages").value(2));
        mockMvc.perform(get(base).param("size", "2").param("page", "1").header("Authorization", auth))
                .andExpect(jsonPath("$.data.content.length()").value(1));
    }

    // ---- E5 lọc qua HTTP -----------------------------------------------------------------------------

    /**
     * {@code action} + {@code actorUserId} + khoảng ngày, từng cái và TỔ HỢP — ở tầng HTTP.
     *
     * <p>Giai đoạn B đã kiểm cùng bộ filter ở tầng truy vấn. Điều tầng đó không kiểm được: tên tham số
     * query có khớp tên tham số method không. Gõ sai một chữ ({@code actorId} thay vì {@code actorUserId})
     * thì Spring bind {@code null}, filter im lặng không áp dụng, và endpoint vẫn trả 200 với ĐẦY ĐỦ dòng
     * — một lỗi rò dữ liệu nhìn y hệt hoạt động bình thường.
     */
    @Test
    void filtersWorkThroughTheQueryStringIncludingCombinations() throws Exception {
        Fixture f = newFixture();
        User other = newUser();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(other.getId()).workspaceId(f.workspaceId).role(WorkspaceRole.ADMIN).build());
        auditLogService.record(f.workspaceId, f.profileId, f.admin.getId(),
                "crm.client_restored", "Client", "c-1");
        auditLogService.record(f.workspaceId, f.profileId, other.getId(),
                "crm.client_soft_deleted", "Client", "c-2");

        String base = "/api/v1/workspaces/" + f.workspaceId + "/audit-logs";
        String auth = bearerFor(f.admin);

        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(jsonPath("$.data.totalElements").value(2));
        mockMvc.perform(get(base).param("action", "crm.client_restored").header("Authorization", auth))
                .andExpect(jsonPath("$.data.totalElements").value(1));
        mockMvc.perform(get(base).param("actorUserId", other.getId()).header("Authorization", auth))
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].action").value("crm.client_soft_deleted"));
        mockMvc.perform(get(base).param("action", "crm.client_soft_deleted")
                        .param("actorUserId", other.getId())
                        .param("from", LocalDateTime.now().minusHours(1).toString())
                        .header("Authorization", auth))
                .andExpect(jsonPath("$.data.totalElements").value(1));
        mockMvc.perform(get(base).param("action", "crm.client_restored")
                        .param("actorUserId", other.getId())
                        .header("Authorization", auth))
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    // ---- E7 fail closed ------------------------------------------------------------------------------

    /**
     * Dòng có {@code profileId = null} KHÔNG được rơi vào kết quả profile-scoped của bất kỳ profile nào.
     *
     * <p>Nhánh này có thật: 7 trong 15 điểm ghi chỉ cầm {@code workspaceId} và resolve ngược qua
     * {@code Workspace.profileId} — cột đó nullable (lỗ hổng F13 D9 / F14 §0). Quy ước Giai đoạn A là ghi
     * {@code null} rồi đi tiếp chứ không ném lỗi; test này ghim vế còn lại ở phía ĐỌC. Nếu ai đó sau này
     * viết {@code (:profileId is null or ...)} cho "linh hoạt", dòng mồ côi hiện ra cho MỌI profile.
     */
    @Test
    void aRowWithNoProfileIdIsInvisibleToEveryProfileScopedQuery() throws Exception {
        Fixture f = newFixture();
        User profileAdmin = newUser();
        grantProfileAccess(profileAdmin, f.profileId, ProfileRole.ADMIN);
        auditLogService.record(f.workspaceId, null, f.admin.getId(),
                "payroll.payment_confirmed", "Payroll", "orphan-1");

        mockMvc.perform(get("/api/v1/profiles/" + f.profileId + "/audit-logs")
                        .header("Authorization", bearerFor(profileAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].targetId", not(hasItem("orphan-1"))));

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(jsonPath("$.data.content[*].targetId", hasItem("orphan-1")));
    }

    // ---- E8 actor ẩn danh ----------------------------------------------------------------------------

    /**
     * Dòng do cron ghi ({@code actorUserId = null}) phải HIỆN, với {@code actor} rỗng — không được làm
     * hỏng cả trang.
     *
     * <p>Đây là {@code P7-12} ở tầng HTTP: bản đầu của Giai đoạn C tra {@code Map.of().get(null)} và ném
     * NPE, tức đúng một dòng cron làm 500 cả trang. Unit test ghim ở tầng service; test này ghim thứ
     * người dùng thật sự nhìn thấy.
     */
    @Test
    void aCronRowWithNoActorRendersWithANullActorInsteadOfBreakingThePage() throws Exception {
        Fixture f = newFixture();
        auditLogService.record(f.workspaceId, f.profileId, null,
                "workspace.hard_deleted", "Workspace", f.workspaceId);
        auditLogService.record(f.workspaceId, f.profileId, f.admin.getId(),
                "crm.client_restored", "Client", "c-1");

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.content[*].action", hasItem("workspace.hard_deleted")));

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs/actors")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    // ---- E9 D13 end-to-end ---------------------------------------------------------------------------

    /**
     * <b>Vết audit của một thao tác KHÔNG HOÀN TÁC ĐƯỢC vẫn ĐỌC ĐƯỢC sau khi thứ nó ghi lại biến mất.</b>
     *
     * <p>Đây là mắt xích cuối của chuỗi `V12` → `V14` → P7, và là mắt xích duy nhất chưa ai nối:
     * <ul>
     *   <li>{@code V12} (F16 G6) đổi {@code AuditLog_workspaceId_fkey} sang {@code ON DELETE SET NULL},
     *       nên dòng audit sống sót qua hard-delete workspace thay vì bị CASCADE cuốn đi.</li>
     *   <li>Nhưng sống sót xong thì {@code workspaceId} thành {@code null}, và trước {@code V14} không cột
     *       nào còn nói được nó thuộc về ai ⇒ <b>không đường đọc nào tìm lại được nó</b>. Sống sót mà
     *       không ai đọc được thì gần bằng không sống sót.</li>
     *   <li>{@code V14} thêm {@code profileId}, đứng NGOÀI cascade đó (P7 D13).</li>
     * </ul>
     *
     * <p>{@code WorkspaceHardDeleteAuditIntegrationTest} đã ghim rằng dòng CÒN TRONG BẢNG và giữ
     * {@code profileId}. Test này ghim thứ khác hẳn và là thứ người dùng thật sự quan tâm: <b>một admin
     * mở API và ĐỌC ĐƯỢC nó</b>. Hai khẳng định đó không thay thế cho nhau — một dòng có thể còn nguyên
     * trong bảng mà vẫn không endpoint nào trả về.
     */
    @Test
    void anAuditRowSurvivesHardDeleteAndIsStillReadableThroughTheProfileEndpoint() throws Exception {
        Profile profile = profileRepository.save(
                Profile.builder().name("P7E9_" + UUID.randomUUID()).build());
        Workspace doomed = workspaceRepository.save(Workspace.builder()
                .name("P7E9_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .marketplaceOpen(false).build());
        User profileAdmin = newUser();
        grantProfileAccess(profileAdmin, profile.getId(), ProfileRole.ADMIN);

        String targetId = "payroll-" + UUID.randomUUID();
        auditLogService.record(doomed.getId(), profile.getId(), profileAdmin.getId(),
                "payroll.payment_confirmed", "Payroll", targetId);

        hardDeleteScheduler.hardDeleteExpiredWorkspaces();

        // Workspace đã biến mất — đường đọc theo workspace không còn tồn tại để mà thử.
        mockMvc.perform(get("/api/v1/workspaces/" + doomed.getId() + "/audit-logs")
                        .header("Authorization", bearerFor(profileAdmin)))
                .andExpect(status().isForbidden());

        // Nhưng trục profile vẫn trả về nó, với workspaceId đã thành null.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/audit-logs")
                        .param("action", "payroll.payment_confirmed")
                        .header("Authorization", bearerFor(profileAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].targetId", hasItem(targetId)))
                .andExpect(jsonPath("$.data.content[0].workspaceId").doesNotExist())
                .andExpect(jsonPath("$.data.content[0].profileId").value(profile.getId()));
    }

    // ---- lỗ E bỏ sót, rà lại 2026-09-03 --------------------------------------------------------------

    /**
     * <b>Phân trang phải ỔN ĐỊNH: đi hết các trang phải thấy ĐÚNG mỗi dòng một lần.</b>
     *
     * <p>Câu truy vấn sắp theo {@code createdAt desc} và <b>không có tiêu chí phụ nào</b>. Khi nhiều dòng
     * trùng {@code createdAt} — chuyện bình thường với một lượt ghi hàng loạt, hoặc một cron ghi nhiều
     * dòng liên tiếp — Postgres được tự do trả chúng theo thứ tự bất kỳ, và thứ tự ấy <b>không bắt buộc
     * giống nhau giữa hai câu truy vấn</b>. Với {@code LIMIT/OFFSET}, hệ quả là một dòng có thể xuất hiện
     * ở CẢ trang 0 lẫn trang 1, còn một dòng khác không xuất hiện ở đâu cả.
     *
     * <p>Test {@code paginationSplitsRowsAcrossPagesWithTheClampedSize} KHÔNG bắt được chuyện này: nó chỉ
     * đếm số phần tử mỗi trang. Test này gom {@code id} qua tất cả các trang rồi so với tập thật.
     */
    @Test
    void pagingThroughEveryPageYieldsEachRowExactlyOnce() throws Exception {
        Fixture f = newFixture();
        int total = 12;
        // TRÙNG createdAt CÓ CHỦ Ý. Gọi auditLogService.record() trong vòng lặp thì mỗi dòng thường lệch
        // nhau vài micro giây, nên rủi ro "sắp xếp không ổn định" HIẾM KHI bị chạm — test sẽ xanh hôm nay
        // và đỏ vào một ngày có ghi hàng loạt. Ghim mốc thời gian bằng nhau để nhánh đó LUÔN được đi qua.
        LocalDateTime sameInstant = LocalDateTime.now();
        for (int i = 0; i < total; i++) {
            auditLogRepository.save(xyz.hustlytasker.portal.entity.AuditLog.builder()
                    .workspaceId(f.workspaceId).profileId(f.profileId).actorUserId(f.admin.getId())
                    .action("crm.client_restored").targetType("Client").targetId("row-" + i)
                    .createdAt(sameInstant)
                    .build());
        }
        String base = "/api/v1/workspaces/" + f.workspaceId + "/audit-logs";
        String auth = bearerFor(f.admin);

        java.util.List<String> seen = new java.util.ArrayList<>();
        for (int page = 0; page < total; page++) {
            String body = mockMvc.perform(get(base).param("size", "1").param("page", String.valueOf(page))
                            .header("Authorization", auth))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("\"targetId\":\"(row-\\d+)\"").matcher(body);
            if (m.find()) {
                seen.add(m.group(1));
            }
        }

        assertEquals(total, seen.size(), "mỗi trang size=1 phải trả đúng 1 dòng");
        assertEquals(total, new java.util.HashSet<>(seen).size(),
                "đi hết các trang phải thấy ĐÚNG MỖI DÒNG MỘT LẦN — trùng lặp nghĩa là có dòng khác bị bỏ "
                        + "sót hoàn toàn, và một nhật ký audit bỏ sót dòng thì vô dụng đúng lúc cần nhất");
    }

    /**
     * <b>{@code redactSensitive} thật sự chạy trên đường HTTP, với redactor THẬT.</b>
     *
     * <p>Ba tầng test hiện có đều không chứng minh được điều này:
     * {@code AuditDataRedactorTest} kiểm util một mình; {@code AuditLogQueryServiceImplTest} dùng redactor
     * MOCK (nó chỉ chứng minh service có GỌI, không chứng minh kết quả gọi ra sao); và không test tích hợp
     * nào có dòng {@code beforeData} khác {@code null} — vì đường ghi cố ý chưa nhận cột đó
     * ({@code Q-P7-3}).
     *
     * <p>Đây là một cổng BẢO MẬT. "Bean có được nối đúng không" là câu hỏi phải trả lời bằng một request
     * thật, không bằng suy luận — và ghi vào {@code AuditLog} trực tiếp qua repository ở đây là cách duy
     * nhất dựng được dòng dữ liệu đó cho tới khi {@code Q-P7-3} được mở.
     */
    @Test
    void sensitiveJsonIsRedactedOnTheRealHttpPathNotJustInTheUnitTest() throws Exception {
        Fixture f = newFixture();
        auditLogRepository.save(xyz.hustlytasker.portal.entity.AuditLog.builder()
                .workspaceId(f.workspaceId).profileId(f.profileId).actorUserId(f.admin.getId())
                .action("crm.client_restored").targetType("Client").targetId("redact-1")
                .beforeData("{\"password\":\"hunter2\",\"note\":\"giu nguyen\"}")
                .createdAt(LocalDateTime.now())
                .build());

        String body = mockMvc.perform(get("/api/v1/workspaces/" + f.workspaceId + "/audit-logs")
                        .header("Authorization", bearerFor(f.admin)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertFalse(body.contains("hunter2"),
                "mật khẩu KHÔNG được đi ra ngoài qua response thật — nếu dòng này đỏ thì redactor đang "
                        + "không được nối vào đường đọc, dù mọi unit test của nó vẫn xanh");
        assertTrue(body.contains("REDACTED"));
        assertTrue(body.contains("giu nguyen"), "trường không nhạy cảm vẫn phải đọc được");
    }

    /** Ba route của trục profile cũng phải trả đúng hình dạng, không chỉ 401/403. */
    @Test
    void theProfileAxisActionTypesAndActorsReturnRealData() throws Exception {
        Fixture f = newFixture();
        User profileAdmin = newUser();
        grantProfileAccess(profileAdmin, f.profileId, ProfileRole.ADMIN);
        auditLogService.record(null, f.profileId, f.admin.getId(),
                "crm.share_link_created", "ClientShareLink", "l-1");
        String auth = bearerFor(profileAdmin);

        mockMvc.perform(get("/api/v1/profiles/" + f.profileId + "/audit-logs/action-types")
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0]").value("crm.share_link_created"));

        mockMvc.perform(get("/api/v1/profiles/" + f.profileId + "/audit-logs/actors")
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(f.admin.getId()));
    }

    // ---- G1: ô trống mà bảng luật × đường đi tìm ra ---------------------------------------------------

    /**
     * <b>P7 G1.</b> Bốn route con ({@code /action-types} và {@code /actors} của cả hai trục) trước lượt
     * này chỉ được kiểm hai thứ: <b>401 khi ẩn danh</b> ({@code everyRouteRejectsAnonymousCallers}) và
     * <b>hình dạng JSON khi ĐÚNG vai</b>. Ô "sai vai ⇒ 403" bỏ trống ở cả bốn — nó chỉ được kiểm trên hai
     * route tìm kiếm ({@code W1}/{@code P1}).
     *
     * <p>Đó chính là loại ô mà bảng luật × đường đi tồn tại để tìm: mỗi route con <i>đều</i> có test, và
     * <i>luật</i> "chỉ ADMIN đọc được" thì cũng có test — nhưng cái bắt tay giữa hai thứ đó thì không.
     * Cùng hình dạng {@code P7-14}, và cùng lý do F04 G2 phải kẻ bảng.
     *
     * <p><b>Ba vai sai, mỗi vai một loại nhầm lẫn khác nhau:</b> workspace MEMBER (đúng tenant, thiếu
     * quyền), workspace ADMIN gọi trục profile (đúng quyền, <b>sai trục</b> — vai nguy hiểm nhất vì trục
     * profile là đường DUY NHẤT thấy dòng {@code workspaceId = null}), và profile USER (đúng trục, thiếu
     * quyền).
     */
    @Test
    void theFourSubRoutesRejectEveryInsufficientRoleNotJustAnonymousCallers() throws Exception {
        Fixture f = newFixture();
        User wsMember = newUser();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(wsMember.getId()).workspaceId(f.workspaceId).role(WorkspaceRole.MEMBER).build());
        User profileUser = newUser();
        grantProfileAccess(profileUser, f.profileId, ProfileRole.USER);

        String wsBase = "/api/v1/workspaces/" + f.workspaceId + "/audit-logs";
        String pfBase = "/api/v1/profiles/" + f.profileId + "/audit-logs";

        for (String sub : new String[]{"/action-types", "/actors"}) {
            // Trục workspace: MEMBER thường không đủ quyền đọc nhật ký.
            mockMvc.perform(get(wsBase + sub).header("Authorization", bearerFor(wsMember)))
                    .andExpect(status().isForbidden());

            // Trục profile: ADMIN của workspace KHÔNG tự động đọc được — f.admin là ADMIN thật của
            // workspace nằm TRONG chính profile này, nên nếu hai trục lỡ dùng chung guard thì đúng
            // assertion này đỏ.
            mockMvc.perform(get(pfBase + sub).header("Authorization", bearerFor(f.admin)))
                    .andExpect(status().isForbidden());

            // Trục profile: đúng trục nhưng vai USER.
            mockMvc.perform(get(pfBase + sub).header("Authorization", bearerFor(profileUser)))
                    .andExpect(status().isForbidden());
        }
    }

    /**
     * <b>P7 G1.</b> Ô trống thứ hai: IDOR trên hai route con của trục profile. Trục workspace đã có
     * ({@code anAdminOfOneWorkspaceCannotReadAnotherWorkspacesAuditTrail} kiểm cả ba route), trục profile
     * thì chỉ kiểm route tìm kiếm.
     *
     * <p>Khác test ngay trên ở chỗ kẻ gọi có <b>đúng vai ADMIN của một profile khác</b> — tức guard phải
     * so id, không chỉ so vai.
     */
    @Test
    void theProfileSubRoutesBlockAnAdminOfADifferentProfile() throws Exception {
        Fixture mine = newFixture();
        Fixture theirs = newFixture();
        User admin = newUser();
        grantProfileAccess(admin, mine.profileId, ProfileRole.ADMIN);

        for (String sub : new String[]{"/action-types", "/actors"}) {
            mockMvc.perform(get("/api/v1/profiles/" + theirs.profileId + "/audit-logs" + sub)
                            .header("Authorization", bearerFor(admin)))
                    .andExpect(status().isForbidden());
        }
    }

    // ---- hạ tầng test --------------------------------------------------------------------------------

    private static org.hamcrest.Matcher<Object> nullValueString() {
        return org.hamcrest.Matchers.nullValue();
    }

    private record Fixture(String profileId, String workspaceId, User admin) { }

    /** Mỗi test một profile + workspace + admin RIÊNG — suite dùng chung container, không reset DB. */
    private Fixture newFixture() {
        Profile profile = profileRepository.save(
                Profile.builder().name("P7Ctl_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("P7Ctl_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(false).build());
        User admin = newUser();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        return new Fixture(profile.getId(), ws.getId(), admin);
    }

    private User newUser() {
        String username = "p7ctl_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private void grantProfileAccess(User user, String profileId, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(user.getId()).profileId(profileId).role(role)
                .grantedAt(LocalDateTime.now()).build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(
                user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
