package xyz.hustlytasker.availability;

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
import xyz.hustlytasker.availability.entity.ScheduleException;
import xyz.hustlytasker.availability.entity.ScheduleExceptionType;
import xyz.hustlytasker.availability.entity.ScheduleRule;
import xyz.hustlytasker.availability.repository.ScheduleExceptionRepository;
import xyz.hustlytasker.availability.repository.ScheduleRuleRepository;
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

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P1 Giai đoạn D — lá chắn IDOR cho hai endpoint xoá của {@code availability}.
 *
 * <h2>Lỗ hổng mà class này ghim lại</h2>
 * Lượt P1 đầu tiên (2026-09-06) viết:
 * <pre>{@code
 * workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
 * scheduleRuleRepository.deleteById(ruleId); // Should ideally check ownership
 * }</pre>
 * Chú thích đó nói đúng vấn đề rồi để nguyên. {@code verifyAccess} trả lời <b>"anh có ở trong
 * workspace này không"</b>, còn {@code deleteById} thì <b>không nhìn workspace lẫn chủ sở hữu</b> —
 * nên bất kỳ thành viên của bất kỳ workspace nào cũng xoá được bất kỳ dòng lịch nào trong toàn hệ
 * thống, chỉ cần biết id.
 *
 * <h2>Vì sao lưới tự động KHÔNG bắt được, và tài liệu từng ghi ngược lại</h2>
 * {@code PROJECT_STATE} ghi *"IDOR defense validated by WorkspaceScopedRepositoryTest"*. Lưới đó
 * <b>cố ý bỏ qua</b> lookup/xoá một-dòng-theo-khoá-chính (xem javadoc của chính nó: *"Cố ý KHÔNG
 * kiểm single-entity lookup … gồm cả findById kế thừa"*) — nó soi truy vấn NHIỀU dòng và
 * {@code @Modifying}. {@code deleteById} không thuộc cả hai. Tức lưới chưa từng nhìn vào dòng code
 * này, và test tay dưới đây là thứ DUY NHẤT đứng canh — cùng vai trò mà P4 {@code H2} đã ghi cho
 * bốn bảng không có trục workspace. <b>Xoá chúng là mở lại đúng lỗ đó.</b>
 *
 * <h2>Vì sao seed thẳng qua repository</h2>
 * Đường ghi của P1 ({@code upsertScheduleRule} / {@code createBatchScheduleExceptions}) hiện đặt
 * {@code profileId = userId}, mà cột đó có FK {@code ON DELETE RESTRICT} sang {@code Profile(id)} —
 * nên mọi lệnh ghi qua service đều ném trên database thật. Đó là một lỗi KHÁC, còn mở. Seed thẳng
 * qua repository với {@code profileId} hợp lệ giữ cho class này đo đúng một thứ: <b>quyền xoá</b>.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class AvailabilityIdorIntegrationTest {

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
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ScheduleRuleRepository scheduleRuleRepository;
    @Autowired private ScheduleExceptionRepository scheduleExceptionRepository;

    private Workspace newWorkspace(String prefix) {
        Profile profile = profileRepository.save(
                Profile.builder().name(prefix + "_profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(prefix + "_ws_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
    }

    private User newMember(Workspace ws, String prefix, WorkspaceRole wsRole) {
        User user = userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(wsRole).build());
        return user;
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** {@code profileId} lấy từ chính workspace — hàng hợp lệ, thoả FK sang {@code Profile}. */
    private ScheduleRule seedRule(Workspace ws, User owner) {
        ScheduleRule rule = new ScheduleRule();
        rule.setId(UUID.randomUUID().toString());
        rule.setWorkspaceId(ws.getId());
        rule.setUserId(owner.getId());
        rule.setProfileId(ws.getProfileId());
        rule.setDayOfWeek(1);
        rule.setStartTime("09:00");
        rule.setEndTime("17:00");
        rule.setTimezone("Asia/Ho_Chi_Minh");
        rule.setIsActive(true);
        rule.setUpdatedById(owner.getId());
        return scheduleRuleRepository.save(rule);
    }

    private ScheduleException seedException(Workspace ws, User owner) {
        ScheduleException ex = new ScheduleException();
        ex.setId(UUID.randomUUID().toString());
        ex.setWorkspaceId(ws.getId());
        ex.setUserId(owner.getId());
        ex.setProfileId(ws.getProfileId());
        ex.setDate(LocalDateTime.of(2026, 9, 10, 0, 0));
        ex.setStartTime("09:00");
        ex.setEndTime("12:00");
        ex.setType(ScheduleExceptionType.BLOCK);
        ex.setReason("nghỉ khám");
        ex.setUpdatedById(owner.getId());
        return scheduleExceptionRepository.save(ex);
    }

    private String rulePath(Workspace ws, String ruleId) {
        return "/api/v1/workspaces/" + ws.getId() + "/availability/rules/" + ruleId;
    }

    private String exceptionPath(Workspace ws, String exceptionId) {
        return "/api/v1/workspaces/" + ws.getId() + "/availability/exceptions/" + exceptionId;
    }

    // ---------------------------------------------------------------------------------
    // Vế 1 — đồng nghiệp trong CÙNG workspace
    // ---------------------------------------------------------------------------------

    /**
     * Vế mà {@code verifyAccess} <b>về bản chất</b> không thể thấy: cả hai người đều là thành viên
     * hợp lệ của cùng workspace, nên guard cũ trả lời "được" một cách hoàn toàn đúng đắn — rồi
     * {@code deleteById} xoá dòng của người kia.
     */
    @Test
    void deleteRule_byAnotherMemberOfTheSameWorkspace_isRejectedAndLeavesTheRowIntact() throws Exception {
        Workspace ws = newWorkspace("idor_rule_same");
        User owner = newMember(ws, "owner", WorkspaceRole.MEMBER);
        User colleague = newMember(ws, "colleague", WorkspaceRole.MEMBER);
        ScheduleRule rule = seedRule(ws, owner);

        mockMvc.perform(delete(rulePath(ws, rule.getId()))
                        .with(csrf()).header("Authorization", bearerFor(colleague)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1253));

        // Mệnh đề thật: dòng CÒN NGUYÊN. Một mã lỗi đúng mà dữ liệu vẫn bay là vá nửa vời.
        assertTrue(scheduleRuleRepository.findById(rule.getId()).isPresent(),
                "lịch của người khác phải còn nguyên sau lượt xoá bị từ chối");
    }

    @Test
    void deleteException_byAnotherMemberOfTheSameWorkspace_isRejectedAndLeavesTheRowIntact() throws Exception {
        Workspace ws = newWorkspace("idor_exc_same");
        User owner = newMember(ws, "owner", WorkspaceRole.MEMBER);
        User colleague = newMember(ws, "colleague", WorkspaceRole.MEMBER);
        ScheduleException ex = seedException(ws, owner);

        mockMvc.perform(delete(exceptionPath(ws, ex.getId()))
                        .with(csrf()).header("Authorization", bearerFor(colleague)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1254));

        assertTrue(scheduleExceptionRepository.findById(ex.getId()).isPresent(),
                "ngoại lệ của người khác phải còn nguyên sau lượt xoá bị từ chối");
    }

    /**
     * ⚠️ ADMIN của workspace cũng KHÔNG xoá được lịch của người khác — cố ý, đúng Giai đoạn C
     * ("không ai sửa được lịch của người khác"). Cụm ADMIN chỉ có quyền ĐỌC. Nếu về sau ai đó mở
     * quyền ghi cho ADMIN, dòng này đỏ và buộc họ nói ra rằng đó là một quyết định.
     */
    @Test
    void deleteRule_byWorkspaceAdmin_isAlsoRejected_becauseOnlyTheOwnerMayDelete() throws Exception {
        Workspace ws = newWorkspace("idor_rule_admin");
        User owner = newMember(ws, "owner", WorkspaceRole.MEMBER);
        User admin = newMember(ws, "admin", WorkspaceRole.ADMIN);
        ScheduleRule rule = seedRule(ws, owner);

        mockMvc.perform(delete(rulePath(ws, rule.getId()))
                        .with(csrf()).header("Authorization", bearerFor(admin)))
                .andExpect(status().isNotFound());

        assertTrue(scheduleRuleRepository.findById(rule.getId()).isPresent());
    }

    // ---------------------------------------------------------------------------------
    // Vế 2 — xuyên workspace
    // ---------------------------------------------------------------------------------

    /**
     * Kẻ gọi truyền {@code workspaceId} của CHÍNH MÌNH — nên {@code verifyAccess} qua sạch — nhưng
     * {@code ruleId} thuộc workspace khác. Đây là lối đi mà một guard chỉ kiểm tư cách thành viên
     * không bao giờ chặn được, vì nó không bao giờ so hai thứ đó với nhau.
     */
    @Test
    void deleteRule_usingOwnWorkspaceIdButAnotherWorkspacesRuleId_isRejected() throws Exception {
        Workspace victimWs = newWorkspace("idor_rule_victim");
        User victim = newMember(victimWs, "victim", WorkspaceRole.MEMBER);
        ScheduleRule rule = seedRule(victimWs, victim);

        Workspace attackerWs = newWorkspace("idor_rule_attacker");
        User attacker = newMember(attackerWs, "attacker", WorkspaceRole.MEMBER);

        mockMvc.perform(delete(rulePath(attackerWs, rule.getId()))
                        .with(csrf()).header("Authorization", bearerFor(attacker)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1253));

        assertTrue(scheduleRuleRepository.findById(rule.getId()).isPresent(),
                "lịch của workspace khác phải còn nguyên");
    }

    @Test
    void deleteException_usingOwnWorkspaceIdButAnotherWorkspacesExceptionId_isRejected() throws Exception {
        Workspace victimWs = newWorkspace("idor_exc_victim");
        User victim = newMember(victimWs, "victim", WorkspaceRole.MEMBER);
        ScheduleException ex = seedException(victimWs, victim);

        Workspace attackerWs = newWorkspace("idor_exc_attacker");
        User attacker = newMember(attackerWs, "attacker", WorkspaceRole.MEMBER);

        mockMvc.perform(delete(exceptionPath(attackerWs, ex.getId()))
                        .with(csrf()).header("Authorization", bearerFor(attacker)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1254));

        assertTrue(scheduleExceptionRepository.findById(ex.getId()).isPresent());
    }

    /**
     * Người ngoài hoàn toàn: dùng ĐÚNG {@code workspaceId} của nạn nhân nhưng không phải thành viên.
     * Phải dừng ngay ở {@code verifyAccess} với {@code 1103}, KHÔNG rơi xuống {@code 1253} — nếu
     * rơi xuống, mã lỗi vô tình xác nhận "workspace này có tồn tại".
     */
    @Test
    void deleteRule_byACompleteOutsider_stopsAtTheWorkspaceGuard() throws Exception {
        Workspace victimWs = newWorkspace("idor_rule_outsider");
        User victim = newMember(victimWs, "victim", WorkspaceRole.MEMBER);
        ScheduleRule rule = seedRule(victimWs, victim);

        Workspace otherWs = newWorkspace("idor_rule_other");
        User outsider = newMember(otherWs, "outsider", WorkspaceRole.MEMBER);

        mockMvc.perform(delete(rulePath(victimWs, rule.getId()))
                        .with(csrf()).header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));

        assertTrue(scheduleRuleRepository.findById(rule.getId()).isPresent());
    }

    // ---------------------------------------------------------------------------------
    // Vế 3 — mặt đối chứng: chủ sở hữu vẫn xoá được
    // ---------------------------------------------------------------------------------

    /**
     * Không có hai test này thì một bản vá "cấm tất" (luôn ném) cũng làm mọi test trên xanh —
     * và tính năng thì hỏng.
     */
    @Test
    void deleteRule_byItsOwner_succeeds() throws Exception {
        Workspace ws = newWorkspace("idor_rule_ok");
        User owner = newMember(ws, "owner", WorkspaceRole.MEMBER);
        ScheduleRule rule = seedRule(ws, owner);

        mockMvc.perform(delete(rulePath(ws, rule.getId()))
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        assertTrue(scheduleRuleRepository.findById(rule.getId()).isEmpty(),
                "chủ sở hữu xoá thì dòng phải biến mất thật");
    }

    @Test
    void deleteException_byItsOwner_succeeds() throws Exception {
        Workspace ws = newWorkspace("idor_exc_ok");
        User owner = newMember(ws, "owner", WorkspaceRole.MEMBER);
        ScheduleException ex = seedException(ws, owner);

        mockMvc.perform(delete(exceptionPath(ws, ex.getId()))
                        .with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        assertTrue(scheduleExceptionRepository.findById(ex.getId()).isEmpty());
    }

    /** Id không có thật ⇒ cùng 404 như "của người khác" — không phân biệt được hai trường hợp. */
    @Test
    void deleteRule_withAnIdThatNeverExisted_looksIdenticalToOneOwnedBySomeoneElse() throws Exception {
        Workspace ws = newWorkspace("idor_rule_missing");
        User member = newMember(ws, "member", WorkspaceRole.MEMBER);

        mockMvc.perform(delete(rulePath(ws, UUID.randomUUID().toString()))
                        .with(csrf()).header("Authorization", bearerFor(member)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1253));
    }
}
