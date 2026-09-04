package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P7 Giai đoạn B — sáu câu truy vấn của {@link AuditLogRepository} phải <b>CHẠY</b>, không chỉ parse.
 *
 * <h2>Vì sao test này tồn tại ở Giai đoạn B chứ không đợi Giai đoạn E</h2>
 * Boot được context chỉ chứng minh Hibernate <i>dịch</i> được JPQL. Nó không chứng minh câu SQL sinh ra
 * chạy được trên Postgres, và càng không chứng minh nó trả về đúng tập dòng. Vòng review F01 đã đặt tên
 * cho đúng loại lỗi này — <i>"code đúng nhưng chưa bao giờ chạy trong môi trường nó giả định"</i> — và
 * xếp nó là loại tốn kém nhất trong repo này. Sáu câu mới mà không câu nào từng chạy là đúng hình dạng đó.
 *
 * <h2>Điều được ghim, và vì sao nó là TRỌNG TÂM của P7 chứ không phải một chi tiết</h2>
 * {@code AuditLog} có hai trục tenant KHÔNG lồng nhau. Một dòng cấp profile ({@code workspaceId = null},
 * ví dụ {@code crm.share_link_created}) <b>phải</b> đọc được qua trục profile và <b>phải không</b> xuất
 * hiện ở bất kỳ truy vấn workspace nào. Đó chính là khoảng trống {@code P7-2} mô tả và {@code V14} đi vá:
 * trước lượt này, khoảng một phần ba vết audit vô hình với chính người có quyền xem chúng.
 *
 * <p>Giai đoạn E sẽ ghim lại điều này ở tầng endpoint (kèm guard, phân trang, IDOR). Ở đây là tầng truy
 * vấn — nếu tầng này sai thì mọi assertion ở tầng trên đều đang đo nhầm thứ.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class AuditLogRepositoryTwoAxisIntegrationTest {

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

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private AuditLogService auditLogService;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private UserRepository userRepository;

    private static final PageRequest FIRST_PAGE = PageRequest.of(0, 25);

    /**
     * Trục workspace thấy dòng của workspace mình, và <b>KHÔNG</b> thấy dòng cấp profile.
     *
     * <p>Nửa sau là phần đáng giá: một câu lọc {@code workspaceId = :id} tự nhiên loại dòng
     * {@code workspaceId = null}, nhưng "tự nhiên" là thứ dễ mất khi ai đó sau này đổi sang
     * {@code (:workspaceId is null or ...)} cho "linh hoạt" — và lúc đó một admin workspace sẽ đọc được
     * cả vết audit cấp profile của những workspace khác trong cùng profile.
     */
    @Test
    void theWorkspaceAxisSeesItsOwnRowsAndNeverTheProfileLevelOnes() {
        Fixture f = newFixture();

        auditLogService.record(f.workspaceId, f.profileId, f.userId,
                "finance.payment_recorded", "Payment", "pay-" + UUID.randomUUID());
        auditLogService.record(null, f.profileId, f.userId,
                "crm.share_link_created", "ClientShareLink", "link-" + UUID.randomUUID());

        Page<AuditLog> page = auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, null, null, FIRST_PAGE);

        assertEquals(1, page.getTotalElements(), "chỉ dòng gắn workspace này");
        assertEquals("finance.payment_recorded", page.getContent().get(0).getAction());
        assertTrue(page.getContent().stream().noneMatch(r -> "crm.share_link_created".equals(r.getAction())),
                "dòng cấp profile (workspaceId = null) KHÔNG được lọt vào truy vấn workspace-scoped");
    }

    /**
     * Trục profile thấy <b>CẢ HAI</b> — và đây là toàn bộ lý do {@code V14} tồn tại.
     */
    @Test
    void theProfileAxisSeesBothWorkspaceRowsAndProfileLevelRows() {
        Fixture f = newFixture();
        String linkId = "link-" + UUID.randomUUID();

        auditLogService.record(f.workspaceId, f.profileId, f.userId,
                "finance.payment_recorded", "Payment", "pay-" + UUID.randomUUID());
        auditLogService.record(null, f.profileId, f.userId,
                "crm.share_link_created", "ClientShareLink", linkId);

        Page<AuditLog> page = auditLogRepository.searchByProfileId(
                f.profileId, null, null, null, null, FIRST_PAGE);

        assertEquals(2, page.getTotalElements());
        assertTrue(page.getContent().stream()
                        .anyMatch(r -> linkId.equals(r.getTargetId()) && r.getWorkspaceId() == null),
                "dòng workspaceId = null PHẢI đọc được qua trục profile — trước V14 nó vô hình với mọi "
                        + "đường đọc, đó chính là P7-2");
    }

    /** Một profile không được nhìn thấy dòng của profile khác. Trục thứ hai cũng phải kín. */
    @Test
    void theProfileAxisDoesNotLeakAcrossProfiles() {
        Fixture mine = newFixture();
        Fixture other = newFixture();

        auditLogService.record(null, other.profileId, other.userId,
                "payroll.bonus_config_updated", "BonusConfig", "cfg-" + UUID.randomUUID());

        Page<AuditLog> page = auditLogRepository.searchByProfileId(
                mine.profileId, null, null, null, null, FIRST_PAGE);

        assertEquals(0, page.getTotalElements(), "trục profile phải kín y như trục workspace");
    }

    /** {@code order by createdAt desc} nằm trong câu JPQL — không phụ thuộc caller có sort hay không. */
    @Test
    void rowsComeBackNewestFirstEvenWhenThePageableCarriesNoSort() {
        Fixture f = newFixture();
        for (int i = 0; i < 3; i++) {
            auditLogService.record(f.workspaceId, f.profileId, f.userId,
                    "crm.client_restored", "Client", "c-" + i);
        }

        List<AuditLog> rows = auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, null, null, FIRST_PAGE).getContent();

        assertEquals(3, rows.size());
        for (int i = 0; i < rows.size() - 1; i++) {
            assertFalse(rows.get(i).getCreatedAt().isBefore(rows.get(i + 1).getCreatedAt()),
                    "mới nhất phải đứng trước — FIRST_PAGE cố ý KHÔNG mang Sort nào");
        }
    }

    /** Bốn filter tuỳ chọn, dùng khuôn {@code (:x is null or ...)}: từng cái và tổ hợp đều phải lọc thật. */
    @Test
    void everyOptionalFilterNarrowsTheResultAndNullMeansNoFilter() {
        Fixture f = newFixture();
        String otherUserId = newUser().getId();

        auditLogService.record(f.workspaceId, f.profileId, f.userId,
                "crm.client_restored", "Client", "c-1");
        auditLogService.record(f.workspaceId, f.profileId, otherUserId,
                "crm.client_soft_deleted", "Client", "c-2");

        assertEquals(2, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, null, null, FIRST_PAGE).getTotalElements(),
                "null = không lọc");
        assertEquals(1, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, "crm.client_restored", null, null, null, FIRST_PAGE).getTotalElements(),
                "lọc theo action");
        assertEquals(1, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, otherUserId, null, null, FIRST_PAGE).getTotalElements(),
                "lọc theo actor");
        assertEquals(2, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, LocalDateTime.now().minusHours(1), null, FIRST_PAGE)
                .getTotalElements(), "from = 1 tiếng trước: cả hai dòng vào");
        assertEquals(0, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, LocalDateTime.now().plusHours(1), null, FIRST_PAGE)
                .getTotalElements(), "from = 1 tiếng sau: không dòng nào");
        assertEquals(0, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, "crm.client_restored", otherUserId, null, null, FIRST_PAGE)
                .getTotalElements(), "tổ hợp action + actor không khớp nhau ⇒ rỗng");
    }

    /**
     * Nửa còn lại của khoảng ngày: {@code to} với GIÁ TRỊ THẬT, và cửa sổ {@code [from, to]} đóng hai đầu.
     *
     * <p><b>Vì sao tách thành test riêng thay vì thêm hai dòng vào test trên:</b> lượt đầu của Giai đoạn B
     * kiểm bốn filter nhưng truyền {@code to = null} ở CẢ CHÍN lời gọi. Cách vá {@code P7-11}
     * ({@code cast(:to as LocalDateTime)}) vẫn được chứng minh — {@code null} chính là ca làm Postgres ném
     * {@code could not determine data type} — nhưng <b>hành vi LỌC của {@code to} thì chưa dòng nào chạm
     * tới</b>. Một bộ test "kiểm bốn filter" mà thực ra kiểm ba là đúng loại §1.2 gọi là "test chứng minh
     * ít hơn vẻ ngoài", và nó nguy hiểm hơn không có test: nó làm người đọc tin rằng đã có.
     */
    @Test
    void theUpperBoundOfTheDateWindowFiltersToo() {
        Fixture f = newFixture();
        auditLogService.record(f.workspaceId, f.profileId, f.userId, "crm.client_restored", "Client", "c-1");

        LocalDateTime now = LocalDateTime.now();

        assertEquals(1, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, null, now.plusHours(1), FIRST_PAGE).getTotalElements(),
                "to = 1 tiếng sau: dòng vừa ghi vẫn nằm trong cửa sổ");
        assertEquals(0, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, null, now.minusHours(1), FIRST_PAGE).getTotalElements(),
                "to = 1 tiếng trước: dòng vừa ghi nằm NGOÀI cửa sổ");
        assertEquals(1, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, now.minusHours(1), now.plusHours(1), FIRST_PAGE)
                .getTotalElements(), "cửa sổ [from, to] bao trọn ⇒ vào");
        assertEquals(0, auditLogRepository.searchByWorkspaceId(
                f.workspaceId, null, null, now.plusHours(1), now.plusHours(2), FIRST_PAGE)
                .getTotalElements(), "cửa sổ nằm hoàn toàn ở tương lai ⇒ rỗng");
        assertEquals(1, auditLogRepository.searchByProfileId(
                f.profileId, null, null, now.minusHours(1), now.plusHours(1), FIRST_PAGE)
                .getTotalElements(), "trục profile dùng cùng cặp cast — chạy được với to có giá trị");
    }

    /** {@code getAuditLogActionTypes} — distinct, và mỗi trục chỉ thấy phần của mình. */
    @Test
    void distinctActionsAreDeduplicatedAndScopedPerAxis() {
        Fixture f = newFixture();
        auditLogService.record(f.workspaceId, f.profileId, f.userId, "crm.client_restored", "Client", "c-1");
        auditLogService.record(f.workspaceId, f.profileId, f.userId, "crm.client_restored", "Client", "c-2");
        auditLogService.record(null, f.profileId, f.userId, "crm.share_link_created", "ClientShareLink", "l-1");

        assertEquals(List.of("crm.client_restored"),
                auditLogRepository.findDistinctActionsByWorkspaceId(f.workspaceId),
                "hai dòng cùng action ⇒ MỘT mục; và action cấp profile không thuộc trục workspace");
        assertEquals(List.of("crm.client_restored", "crm.share_link_created"),
                auditLogRepository.findDistinctActionsByProfileId(f.profileId),
                "trục profile gồm cả hai, sắp theo action");
    }

    /**
     * {@code getAuditLogActors} — {@code join} tường minh sang {@code User} (khoá thô, không
     * {@code @ManyToOne}), và dòng không có actor thì không xuất hiện.
     */
    @Test
    void actorsAreJoinedFromUserAndRowsWithoutAnActorAreOmitted() {
        Fixture f = newFixture();
        auditLogService.record(f.workspaceId, f.profileId, f.userId, "crm.client_restored", "Client", "c-1");
        auditLogService.record(f.workspaceId, f.profileId, f.userId, "crm.client_soft_deleted", "Client", "c-2");
        // Cron không có người thực hiện — actorUserId null, đúng khuôn workspace.hard_deleted.
        auditLogService.record(f.workspaceId, f.profileId, null, "workspace.hard_deleted", "Workspace", f.workspaceId);

        List<AuditLogRepository.ActorProjection> actors =
                auditLogRepository.findDistinctActorsByWorkspaceId(f.workspaceId);

        assertEquals(1, actors.size(), "hai dòng cùng actor ⇒ MỘT mục; dòng actorUserId = null bị inner "
                + "join loại ra, đúng như javadoc câu truy vấn nói");
        assertEquals(f.userId, actors.get(0).getId());
        assertEquals(f.username, actors.get(0).getUsername(), "username lấy từ bảng User, không phải khoá thô");
        assertEquals(1, auditLogRepository.findDistinctActorsByProfileId(f.profileId).size(),
                "bản profile-scoped chạy được và cho cùng kết quả trên tập này");
    }

    // ---- hạ tầng test ------------------------------------------------------------------------------

    private record Fixture(String profileId, String workspaceId, String userId, String username) { }

    /** Mỗi test một profile + workspace + user RIÊNG — suite dùng chung một container, không reset DB. */
    private Fixture newFixture() {
        Profile profile = profileRepository.save(
                Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(false).build());
        User user = newUser();
        return new Fixture(profile.getId(), workspace.getId(), user.getId(), user.getUsername());
    }

    private User newUser() {
        String username = "p7audit_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }
}
