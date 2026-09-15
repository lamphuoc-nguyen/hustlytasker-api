package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.payroll.dto.request.ConfirmPaymentRequest;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.portal.audit.AuditLogService;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P7 F1 / G10 — chứng minh <b>vế (b)</b> của luật ở javadoc {@link AuditLogService} trên database THẬT:
 * với một call site nằm trong {@code @Transactional}, việc để {@code record()} ném <i>thật sự</i> hoàn
 * tác được write nghiệp vụ đã chạy trước đó.
 *
 * <h2>Vì sao cần test này khi đã có test unit</h2>
 * Hai test unit của lượt lật ({@code PayrollPaymentServiceImplTest#revert_auditWriteThrows_*} và
 * {@code PayrollBonusServiceImplTest#revert_auditWriteThrows_*}) chạy bằng Mockito, tức
 * <b>đi vòng qua proxy {@code @Transactional} hoàn toàn</b>. Chúng chứng minh được <i>exception thoát
 * ra</i>, và chúng cũng {@code verify()} rằng lệnh {@code delete} vẫn được gọi — nhưng "được gọi rồi
 * rollback" và "được gọi rồi ở lại" trông y hệt nhau với một mock. Toàn bộ giá trị của việc lật hai chỗ
 * này nằm ở nửa mà Mockito không nhìn thấy.
 *
 * <p>Đây đúng hình dạng bài học {@code P7-15} đã dạy một lần trong chính P7: <b>một lớp bảo vệ có thể
 * tồn tại mà không hoạt động, và mọi test vẫn xanh.</b> Lần đó là {@code try/catch} không bắt được gì;
 * lần này sẽ là "ném để rollback" mà không rollback gì. Cùng một loại sai, nên phải kiểm cùng một cách:
 * transaction thật, Postgres thật, rồi ĐỌC LẠI hàng từ DB.
 *
 * <h2>Vì sao {@code AuditLogService} là {@code @MockitoBean} ở đây</h2>
 * Thứ đang đo là hành vi transaction của <b>CALLER</b>, không phải nội tại của cổng ghi audit. Nửa còn
 * lại của cơ chế — {@code record()} chạy trong transaction vật lý riêng ({@code REQUIRES_NEW}) — đã được
 * {@link AuditWriteRequiresNewIntegrationTest} ghim bằng bean thật. Hai lớp test bổ sung nhau, không
 * thay thế nhau: lớp kia trả lời "lượt ghi audit có tách transaction không", lớp này trả lời "khi nó
 * ném thì nghiệp vụ có bị hoàn tác không".
 *
 * <h2>Ba test này ghim ranh giới đi qua GIỮA hai method của cùng một service</h2>
 * {@code revert()} ném (hàng bị xoá cứng ⇒ mất vết ⇒ vế (a) đúng), {@code confirm()} thì không (hàng ở
 * lại với {@code status = PAID} ⇒ còn vết). Nếu ai đó "dọn cho đồng bộ" hai method này về cùng một kiểu,
 * đúng một trong ba test dưới đây sẽ đỏ.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class AuditFailureRollbackIntegrationTest {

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

    /** Cổng ghi audit bị ép hỏng — xem javadoc lớp về vì sao đây là mock chứ không phải bean thật. */
    @MockitoBean
    private AuditLogService auditLogService;

    @Autowired private PayrollPaymentService payrollPaymentService;
    @Autowired private PayrollBonusService payrollBonusService;
    @Autowired private PayrollRepository payrollRepository;
    @Autowired private PayrollLockRepository payrollLockRepository;
    @Autowired private MonthlyBonusRepository monthlyBonusRepository;
    @Autowired private MonthlyRankRepository monthlyRankRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private xyz.hustlytasker.tenant.repository.ProfileAccessRepository profileAccessRepository;

    private record Fixture(String workspaceId, String profileId, String adminId, String editorId) {
    }

    private Fixture newFixture() {
        Profile profile = profileRepository.save(
                Profile.builder().name("P7F1Profile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Tháng 8/2026 P7F1_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build());
        User admin = userRepository.save(User.builder()
                .username("p7f1_admin_" + UUID.randomUUID()).email("p7f1admin_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        User editor = userRepository.save(User.builder()
                .username("p7f1_editor_" + UUID.randomUUID()).email("p7f1ed_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        // AF B5 (OPEN_ITEMS N46): ghi lương nay đòi (a) Profile ADMIN và confirm đòi (3) người nhận là thành viên workspace — fixture
        // cũ chỉ cấp Workspace ADMIN và editor ngoài workspace, nên cả ba test dừng ở guard (AppException) trước khi tới cổng audit
        // mà lớp này đo. Luật mới ghim ở ProfileLevelWriteRoleIntegrationTest.
        profileAccessRepository.save(xyz.hustlytasker.tenant.entity.ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(xyz.hustlytasker.tenant.entity.ProfileRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        return new Fixture(ws.getId(), profile.getId(), admin.getId(), editor.getId());
    }

    private void makeAuditWriteFail() {
        Mockito.doThrow(new IllegalStateException("audit down"))
                .when(auditLogService).record(Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any());
    }

    /**
     * {@code payroll.payment_reverted} — lời gọi TRẦN, vế (a) và (b) đều đúng.
     *
     * <p>Đây là assertion mà test unit không thể đưa ra: sau khi exception thoát ra, <b>đọc lại từ
     * Postgres</b> và hàng {@code Payroll} phải VẪN CÒN. Nếu bọc lại {@code try/catch}, hàng biến mất và
     * chu kỳ đó vĩnh viễn trông như "chưa từng trả lương" mà không dòng audit nào nói ngược lại.
     */
    @Test
    void payrollPaymentRevert_whenTheAuditWriteThrows_theHardDeleteIsRolledBack() {
        Fixture f = newFixture();
        payrollRepository.save(Payroll.builder()
                .userId(f.editorId()).month(8).year(2026)
                .workspaceId(f.workspaceId()).profileId(f.profileId())
                .baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(Payroll.STATUS_PAID).paidAt(LocalDateTime.now()).build());
        makeAuditWriteFail();

        assertThrows(IllegalStateException.class,
                () -> payrollPaymentService.revert(f.adminId(), f.workspaceId(), f.editorId()));

        assertTrue(payrollRepository
                        .findByUserIdAndMonthAndYearAndWorkspaceId(f.editorId(), 8, 2026, f.workspaceId())
                        .isPresent(),
                "Vế (b) của luật P7 F1: revert() có @Transactional, nên khi lời gọi record() TRẦN ném, "
                        + "lệnh delete phải được hoàn tác. Assertion này đỏ nghĩa là việc để ném không "
                        + "rollback được gì — tức lời gọi trần chỉ đang trả 500 cho một thao tác đã xoá "
                        + "xong, đúng thứ vế (b) tồn tại để ngăn.");
    }

    /**
     * {@code payroll.bonus_reverted} — cùng luật, nhưng ba lệnh xoá thay vì một.
     *
     * <p>Ghim cả ba bảng chứ không chỉ {@code PayrollLock}: nếu sau này ai đó tách một trong ba ra khỏi
     * transaction, hai cái còn lại rollback và cái đó thì không — một chu kỳ nửa xoá nửa còn, và đó là
     * trạng thái không method nào trong {@code payroll} biết đọc.
     */
    @Test
    void payrollBonusRevert_whenTheAuditWriteThrows_allThreeDeletesAreRolledBack() {
        Fixture f = newFixture();
        payrollLockRepository.save(PayrollLock.builder()
                .month(8).year(2026).workspaceId(f.workspaceId()).profileId(f.profileId())
                .isLocked(true).lockedBy(f.adminId()).lockedAt(LocalDateTime.now()).build());
        monthlyBonusRepository.save(MonthlyBonus.builder()
                .userId(f.editorId()).month(8).year(2026)
                .workspaceId(f.workspaceId()).profileId(f.profileId())
                .rank(1).revenue(BigDecimal.valueOf(100)).bonusAmount(BigDecimal.TEN)
                .bonusPercent(BigDecimal.TEN).executionTimeHours(0d)
                .calculatedAt(LocalDateTime.now()).build());
        monthlyRankRepository.save(MonthlyRank.builder()
                .userId(f.editorId()).month(8).year(2026)
                .workspaceId(f.workspaceId()).profileId(f.profileId())
                .totalTasks(1).totalPenalty(0).errorRate(0d).rank("UNRANKED").build());
        makeAuditWriteFail();

        assertThrows(IllegalStateException.class,
                () -> payrollBonusService.revert(f.adminId(), f.workspaceId()));

        assertTrue(payrollLockRepository
                        .findByMonthAndYearAndWorkspaceId(8, 2026, f.workspaceId()).isPresent(),
                "PayrollLock phải được rollback cùng hai bảng kia — xoá lock CHÍNH LÀ unlock (state "
                        + "diagram §4), nên mất nó là mở khoá một chu kỳ mà không dòng audit nào ghi lại.");
        assertEquals(1, monthlyBonusRepository.findAll().stream()
                        .filter(b -> f.workspaceId().equals(b.getWorkspaceId())).count(),
                "MonthlyBonus phải được rollback");
        assertEquals(1, monthlyRankRepository.findAll().stream()
                        .filter(r -> f.workspaceId().equals(r.getWorkspaceId())).count(),
                "MonthlyRank phải được rollback");
    }

    /**
     * Vế đối chứng — {@code payroll.payment_confirmed} BỌC, và cùng một lỗi audit KHÔNG chặn nó.
     *
     * <p>Không có test này thì hai test trên chỉ chứng minh "audit hỏng làm hỏng mọi thứ", chứ không
     * chứng minh có một ranh giới. Ranh giới đi qua giữa {@code confirm} và {@code revert} của CÙNG một
     * service, và lý do là vế (a): hàng {@code Payroll} mà confirm tạo ra ở lại với {@code status = PAID}
     * và {@code paidAt}, tức bản thân nó đã là vết.
     */
    @Test
    void payrollPaymentConfirm_whenTheAuditWriteThrows_theBusinessWriteStillCommits() {
        Fixture f = newFixture();
        // Payments are only recordable in a locked cycle.
        payrollLockRepository.save(PayrollLock.builder()
                .month(8).year(2026).workspaceId(f.workspaceId()).profileId(f.profileId())
                .isLocked(true).lockedBy(f.adminId()).lockedAt(LocalDateTime.now()).build());
        makeAuditWriteFail();

        ConfirmPaymentRequest request = ConfirmPaymentRequest.builder()
                .userId(f.editorId())
                .baseSalary(BigDecimal.TEN)
                .bonus(BigDecimal.ZERO)
                .totalAmount(BigDecimal.TEN)
                .build();

        assertDoesNotThrow(() -> payrollPaymentService.confirm(f.adminId(), f.workspaceId(), request));

        assertTrue(payrollRepository
                        .findByUserIdAndMonthAndYearAndWorkspaceId(f.editorId(), 8, 2026, f.workspaceId())
                        .isPresent(),
                "Vế (a) của luật: confirm() để lại hàng Payroll status=PAID làm vết, nên lượt ghi audit "
                        + "là best-effort và một lỗi audit KHÔNG được chặn việc trả lương.");
    }
}
