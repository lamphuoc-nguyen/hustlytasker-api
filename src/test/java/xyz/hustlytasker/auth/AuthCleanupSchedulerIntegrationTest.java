package xyz.hustlytasker.auth;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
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
import xyz.hustlytasker.auth.entity.EmailVerificationToken;
import xyz.hustlytasker.auth.entity.LoginAttempt;
import xyz.hustlytasker.auth.entity.PasswordResetOTP;
import xyz.hustlytasker.auth.repository.EmailVerificationTokenRepository;
import xyz.hustlytasker.auth.repository.LoginAttemptRepository;
import xyz.hustlytasker.auth.repository.PasswordResetOTPRepository;
import xyz.hustlytasker.auth.scheduler.AuthCleanupScheduler;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

/**
 * F16 D5 — {@link AuthCleanupScheduler}, ba sweep của {@code CronAuthCleanup} (edge #15/#16/#17).
 *
 * <h2>Khác {@code NotificationCleanupSchedulerIntegrationTest} ở một điểm</h2>
 * Ba bảng ở đây <b>không có {@code @CreatedDate}</b> — {@code createdAt}/{@code expiresAt} là cột thường,
 * ghi được thẳng từ test. Nên các mốc được dựng trực tiếp thay vì phải dịch đồng hồ, và đồng hồ tiêm
 * được chỉ còn một việc: cung cấp {@code now} tất định cho scheduler.
 *
 * <h2>Điều đáng test nhất không phải "có xoá không"</h2>
 * Mà là <b>không xoá nhầm</b>: một token còn hạn, một OTP vừa dùng xong chưa qua 7 ngày, một
 * {@code LoginAttempt} chưa tới 90 ngày. Một cửa sổ lưu trữ sai một đơn vị xoá dữ liệu thật và không báo
 * lỗi gì — nên mỗi sweep có cả ca đối chứng, không chỉ ca dương tính.
 *
 * <p>Test cũng ghim kết luận của D5 về hai cột diagram KHÔNG vẽ ({@code usedAt}, {@code invalidatedAt}):
 * chúng không cần vị ngữ riêng vì dòng mang chúng vẫn rơi vào vế {@code expiresAt}. Nếu ai đó sau này
 * thêm một vế cho {@code usedAt}, {@link #aUsedButStillValidTokenIsLeftAloneUntilItExpires()} sẽ đỏ —
 * và đó đúng là lúc cần một quyết định, không phải một lần "dọn dẹp".
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class AuthCleanupSchedulerIntegrationTest {

    private static final int OTP_CONSUMED_RETENTION_DAYS = 7;
    private static final int LOGIN_ATTEMPT_RETENTION_DAYS = 90;

    /** Mốc đứng yên của mọi test trong class. Giá trị cụ thể không quan trọng; tính tất định thì có. */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 2, 3, 30);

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
    @MockitoBean private Clock clock;

    @Autowired private AuthCleanupScheduler scheduler;
    @Autowired private EmailVerificationTokenRepository tokenRepository;
    @Autowired private PasswordResetOTPRepository otpRepository;
    @Autowired private LoginAttemptRepository loginAttemptRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private EntityManager em;

    // ---- edge #15: EmailVerificationToken ---------------------------------------------------------

    @Test
    void anExpiredVerificationTokenIsSweptAndAValidOneIsNot() {
        freezeAt(NOW);
        EmailVerificationToken expired = newToken(NOW.minusMinutes(1), null);
        EmailVerificationToken stillValid = newToken(NOW.plusHours(1), null);

        scheduler.cleanupExpiredAuthArtifacts();

        assertFalse(tokenExists(expired), "hết hạn rồi thì dọn — đường đăng nhập đã từ chối nó từ trước");
        assertTrue(tokenExists(stillValid), "còn hạn thì KHÔNG được đụng tới");
    }

    @Test
    void aUsedButStillValidTokenIsLeftAloneUntilItExpires() {
        // D5 kết luận cột `usedAt` (diagram KHÔNG vẽ) không cần vị ngữ riêng, vì dòng mang nó vẫn rơi
        // vào vế `expiresAt` trong vòng ít giờ. Test này ghim đúng kết luận đó theo cả hai chiều: còn
        // hạn thì ở lại dù đã dùng, hết hạn thì đi. Thêm một vế `usedAt` sẽ làm nửa đầu đỏ.
        freezeAt(NOW);
        EmailVerificationToken usedButFresh = newToken(NOW.plusHours(1), NOW.minusMinutes(5));

        scheduler.cleanupExpiredAuthArtifacts();
        assertTrue(tokenExists(usedButFresh), "đã dùng nhưng chưa hết hạn — vị ngữ của diagram chưa với tới");

        freezeAt(NOW.plusHours(2));
        scheduler.cleanupExpiredAuthArtifacts();
        assertFalse(tokenExists(usedButFresh), "hết hạn thì vế `expiresAt` gom nó, không cần vế `usedAt`");
    }

    // ---- edge #16: PasswordResetOTP ---------------------------------------------------------------

    @Test
    void aConsumedOtpIsKeptForItsForensicWindowThenSwept() {
        freezeAt(NOW);
        // Còn hạn NHƯNG đã dùng gần đây: cả hai vế đều chưa với tới. Đây là ca đối chứng thật sự của
        // edge #16 — không có nó thì không phân biệt được "giữ 7 ngày" với "xoá ngay khi dùng".
        PasswordResetOTP recentlyConsumed = newOtp(NOW.plusMinutes(5), NOW.minusDays(1), null);
        scheduler.cleanupExpiredAuthArtifacts();
        assertTrue(otpExists(recentlyConsumed), "mới dùng hôm qua — cửa sổ pháp y 7 ngày chưa hết");

        freezeAt(NOW.plusDays(OTP_CONSUMED_RETENTION_DAYS + 1));
        scheduler.cleanupExpiredAuthArtifacts();
        assertFalse(otpExists(recentlyConsumed), "quá 7 ngày kể từ lúc dùng thì dọn");
    }

    @Test
    void anInvalidatedOtpNeedsNoPredicateOfItsOwn() {
        // `invalidatedAt` là cột thứ hai diễn đạt "không dùng được nữa", và diagram chỉ vẽ `consumedAt`.
        // D5 kết luận không cần thêm vế: OTP sống 10 phút, nên vế `expiresAt` gom nó gần như ngay lập tức.
        freezeAt(NOW);
        PasswordResetOTP invalidated = newOtp(NOW.minusMinutes(1), null, NOW.minusMinutes(2));

        scheduler.cleanupExpiredAuthArtifacts();

        assertFalse(otpExists(invalidated), "hết hạn là đủ — không cần vị ngữ `invalidatedAt` riêng");
    }

    // ---- edge #17: LoginAttempt -------------------------------------------------------------------

    @Test
    void loginAttemptsAreKeptFor90DaysAndNoLonger() {
        freezeAt(NOW);
        LoginAttempt young = newLoginAttempt(NOW.minusDays(LOGIN_ATTEMPT_RETENTION_DAYS - 1));
        LoginAttempt old = newLoginAttempt(NOW.minusDays(LOGIN_ATTEMPT_RETENTION_DAYS + 1));

        scheduler.cleanupExpiredAuthArtifacts();

        assertTrue(loginAttemptExists(young), "89 ngày — còn trong cửa sổ lưu trữ");
        assertFalse(loginAttemptExists(old), "91 ngày — quá cửa sổ");
    }

    @Test
    void aSuccessfulLoginAttemptIsSweptTheSameWayAFailedOneIs() {
        // Edge #17 chỉ có MỘT vị ngữ: tuổi. Bảng này ghi cả lần thành công lẫn lần thất bại, và một sweep
        // chỉ dọn lần thất bại sẽ để bảng tiếp tục phình — chính vấn đề D5 sinh ra để giải.
        freezeAt(NOW);
        LoginAttempt success = newLoginAttempt(NOW.minusDays(LOGIN_ATTEMPT_RETENTION_DAYS + 1), true);

        scheduler.cleanupExpiredAuthArtifacts();

        assertFalse(loginAttemptExists(success), "tuổi là vị ngữ duy nhất — thành công hay không đều dọn");
    }

    // ---- D2: idempotent ---------------------------------------------------------------------------

    @Test
    void runningTheSweepTwiceIsANoOpTheSecondTime() {
        freezeAt(NOW);
        EmailVerificationToken doomedToken = newToken(NOW.minusMinutes(1), null);
        LoginAttempt keptAttempt = newLoginAttempt(NOW.minusDays(1));

        scheduler.cleanupExpiredAuthArtifacts();
        scheduler.cleanupExpiredAuthArtifacts();

        // Bằng chứng cụ thể cho câu trả lời "không cần lock" của F16 D2.
        assertFalse(tokenExists(doomedToken), "lượt đầu đã dọn");
        assertTrue(loginAttemptExists(keptAttempt), "lượt hai không được lan sang dòng ngoài phạm vi");
    }

    // ---- hạ tầng test ----------------------------------------------------------------------------

    private User newUser() {
        String username = "authcleanup_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private EmailVerificationToken newToken(LocalDateTime expiresAt, LocalDateTime usedAt) {
        User owner = newUser();
        return tokenRepository.saveAndFlush(EmailVerificationToken.builder()
                .userId(owner.getId()).email(owner.getEmail())
                .tokenHash(UUID.randomUUID().toString()).purpose("EMAIL_VERIFICATION")
                .expiresAt(expiresAt).usedAt(usedAt).createdAt(expiresAt.minusHours(1)).build());
    }

    private PasswordResetOTP newOtp(LocalDateTime expiresAt, LocalDateTime consumedAt, LocalDateTime invalidatedAt) {
        User owner = newUser();
        return otpRepository.saveAndFlush(PasswordResetOTP.builder()
                .userId(owner.getId()).email(owner.getEmail())
                .otpHash(UUID.randomUUID().toString()).purpose("PASSWORD_RESET")
                .attemptCount(0).expiresAt(expiresAt).consumedAt(consumedAt).invalidatedAt(invalidatedAt)
                .createdAt(expiresAt.minusMinutes(10)).build());
    }

    private LoginAttempt newLoginAttempt(LocalDateTime createdAt) {
        return newLoginAttempt(createdAt, false);
    }

    /**
     * {@code ipAddress} bắt buộc phải có, dù entity không nói thế — xem F16-1 trong
     * {@code HISTORY_CODE_REVIEWS.md}: DDL là {@code "ipAddress" text NOT NULL}
     * ({@code V1__baseline.sql:877}) còn {@code @Column} của entity lại để mặc định nullable. Test này là
     * chỗ sự lệch đó lộ ra lần đầu.
     */
    private LoginAttempt newLoginAttempt(LocalDateTime createdAt, boolean success) {
        return loginAttemptRepository.saveAndFlush(LoginAttempt.builder()
                .emailTried("attempt_" + UUID.randomUUID() + "@example.com")
                .ipAddress("203.0.113.7")
                .success(success).createdAt(createdAt).build());
    }

    private boolean tokenExists(EmailVerificationToken t) {
        em.clear();
        return tokenRepository.findById(t.getId()).isPresent();
    }

    private boolean otpExists(PasswordResetOTP o) {
        em.clear();
        return otpRepository.findById(o.getId()).isPresent();
    }

    private boolean loginAttemptExists(LoginAttempt a) {
        em.clear();
        return loginAttemptRepository.findById(a.getId()).isPresent();
    }

    /** {@code withZone} phải được stub: scheduler tính ngưỡng qua {@code clock.withZone(UTC)} (D3). */
    private void freezeAt(LocalDateTime utcMoment) {
        Instant instant = utcMoment.toInstant(ZoneOffset.UTC);
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(ZoneId.of("UTC")).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
    }
}
