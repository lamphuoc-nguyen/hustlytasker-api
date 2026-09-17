package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.entity.ClientShareLinkUnlock;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.repository.ClientShareLinkUnlockRepository;
import xyz.hustlytasker.portal.scheduler.PortalShareJanitor;
import xyz.hustlytasker.portal.service.ClientShareLinkAuthService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.repository.ProfileRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * H7 (F09-19) / BG1 — cổng mật khẩu của {@code ClientShareLink}.
 *
 * <p><b>Vì sao file này tồn tại.</b> {@code passphraseHash} được map từ F09 nhưng <b>không service nào
 * đọc nó</b> suốt từ F09 tới F16: một link có đặt mật khẩu hoạt động y hệt link không đặt. Không test
 * nào bắt được điều đó, vì chưa test nào từng đặt mật khẩu cho một link — đúng hình dạng lỗ hổng mà F08
 * Giai đoạn F tìm ra ở đường guest-identity (chưa từng có test gửi header thật qua HTTP). Mỗi
 * {@code @Test} dưới đây ghim một câu mà bản chưa vá trả lời SAI.
 *
 * <p>Gọi thẳng service như {@link PortalGateIntegrationTest}: cổng nằm ở
 * {@code ClientShareLinkAuthServiceImpl.resolveShareToken}, một chỗ duy nhất mà mọi endpoint đi qua, nên
 * ghim ở đó ghim luôn cho cả 14 endpoint hiện có lẫn những cái chưa viết.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class PortalPassphraseIntegrationTest {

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

    @Autowired private ClientShareLinkAuthService authService;
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ClientShareLinkUnlockRepository unlockRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PortalShareJanitor janitor;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private xyz.hustlytasker.portal.sharelink.ClientShareLinkAdminService adminService;

    private static final String PASSPHRASE = "khach-hang-cua-toi-2026";

    // ---- fixtures ------------------------------------------------------------------------------

    /**
     * Mỗi lời gọi một IP riêng: cả hai limiter của /unlock key theo IP và file dùng chung một Redis (F08-13). Bộ đếm, không ngẫu
     * nhiên — bốc trùng IP mà test rate limit đã đốt cạn là đỏ giả 429 (`OPEN_ITEMS` N37).
     */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_IP = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "198.51." + (100 + n / 250) + "." + (1 + n % 250);
    }

    private Profile newProfile() {
        return profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
    }

    /** Xem javadoc {@code PortalGateIntegrationTest.newClient} về vì sao fixture Client phải đi qua JDBC. */
    private Integer newClient(String profileId) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profileId);
    }

    private void softDeleteClient(Integer clientId) {
        jdbc.update("UPDATE \"Client\" SET \"deletedAt\" = now(), \"updatedAt\" = now() WHERE id = ?", clientId);
    }

    /** Trả về token THÔ. {@code passphrase} null ⇒ link không đặt mật khẩu. */
    private String newLink(Integer clientId, String profileId, String passphrase) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId)
                .profileId(profileId)
                .passphraseHash(passphrase == null ? null : passwordEncoder.encode(passphrase))
                .createdAt(LocalDateTime.now())
                .build());
        return raw;
    }

    private String protectedLink() {
        Profile p = newProfile();
        return newLink(newClient(p.getId()), p.getId(), PASSPHRASE);
    }

    private static ErrorCode codeOf(org.junit.jupiter.api.function.Executable call) {
        return assertThrows(AppException.class, call).getErrorCode();
    }

    // ---- Cổng: đây là chính cái H7 mô tả -------------------------------------------------------

    /**
     * <b>Test trung tâm của H7.</b> Trước bản vá, câu này trả về một {@code ShareLinkScope} hợp lệ —
     * tức mật khẩu của link không có tác dụng gì.
     */
    @Test
    void aLinkWithAPassphraseIsRefusedWhenNoUnlockTokenIsPresented() {
        String token = protectedLink();
        assertEquals(ErrorCode.PORTAL_PASSPHRASE_REQUIRED,
                codeOf(() -> authService.resolveShareToken(token, false, isolatedIp(), null)));
    }

    /** Một token mở khoá bịa cũng không mở được — không phải chỉ {@code null} mới bị chặn. */
    @Test
    void aFabricatedUnlockTokenDoesNotOpenTheGate() {
        String token = protectedLink();
        String fake = PortalTokenHasher.generateUnlockToken();
        assertEquals(ErrorCode.PORTAL_PASSPHRASE_REQUIRED,
                codeOf(() -> authService.resolveShareToken(token, false, isolatedIp(), fake)));
    }

    /**
     * OC A7 (OPEN_ITEMS N47-11 (b)): đổi mật khẩu là cách agency "đuổi" người đã biết mật khẩu cũ — nhưng unlock sống 24h
     * trong bảng, không gắn với hash nào ⇒ trước bản vá token cũ vẫn mở cổng tới hết hạn. Cùng luật {@code RV-9} của link
     * review {@code /r/} ({@code SharesServiceImpl.updateShare}).
     */
    @Test
    void changingThePassphraseKillsEveryUnlockTokenIssuedUnderTheOldOne() {
        Profile p = newProfile();
        String token = newLink(newClient(p.getId()), p.getId(), PASSPHRASE);
        String linkId = shareLinkRepository.findByTokenHash(PortalTokenHasher.hash(token)).orElseThrow().getId();
        String ip = isolatedIp();
        String oldUnlock = authService.unlock(token, PASSPHRASE, ip);
        assertNotNull(authService.resolveShareToken(token, false, ip, oldUnlock).rootClientId());

        adminService.setClientShareLinkPassphrase(linkId, p.getId(), "mat-khau-moi-sau-khi-doi", null);

        assertEquals(ErrorCode.PORTAL_PASSPHRASE_REQUIRED,
                codeOf(() -> authService.resolveShareToken(token, false, ip, oldUnlock)));
        String newUnlock = authService.unlock(token, "mat-khau-moi-sau-khi-doi", isolatedIp());
        assertNotNull(authService.resolveShareToken(token, false, ip, newUnlock).rootClientId());
    }

    /** Gỡ rồi đặt lại đúng mật khẩu cũ cũng không làm token cũ sống lại — unlock đã bị xoá ở lượt gỡ. */
    @Test
    void clearingThenRestoringTheSamePassphraseDoesNotResurrectOldUnlockTokens() {
        Profile p = newProfile();
        String token = newLink(newClient(p.getId()), p.getId(), PASSPHRASE);
        String linkId = shareLinkRepository.findByTokenHash(PortalTokenHasher.hash(token)).orElseThrow().getId();
        String ip = isolatedIp();
        String oldUnlock = authService.unlock(token, PASSPHRASE, ip);

        adminService.setClientShareLinkPassphrase(linkId, p.getId(), "", null);
        adminService.setClientShareLinkPassphrase(linkId, p.getId(), PASSPHRASE, null);

        assertEquals(ErrorCode.PORTAL_PASSPHRASE_REQUIRED,
                codeOf(() -> authService.resolveShareToken(token, false, ip, oldUnlock)));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM \"ClientShareLinkUnlock\" WHERE \"clientShareLinkId\" = ?", Integer.class, linkId));
    }

    @Test
    void theCorrectPassphraseYieldsATokenThatOpensTheGate() {
        String token = protectedLink();
        String ip = isolatedIp();

        String unlockToken = authService.unlock(token, PASSPHRASE, ip);
        assertNotNull(unlockToken);

        ShareLinkScope scope = authService.resolveShareToken(token, false, ip, unlockToken);
        assertNotNull(scope.rootClientId());
    }

    /**
     * <b>Không hồi quy cho 14 endpoint đang chạy.</b> Đại đa số link thật không đặt mật khẩu; nếu bản vá
     * làm chúng đòi token mở khoá thì nó vừa vá một lỗ hổng vừa đóng cửa cả module.
     */
    @Test
    void aLinkWithoutAPassphraseKeepsWorkingWithNoUnlockTokenAtAll() {
        Profile p = newProfile();
        String token = newLink(newClient(p.getId()), p.getId(), null);

        ShareLinkScope scope = authService.resolveShareToken(token, false, isolatedIp(), null);
        assertNotNull(scope.rootClientId());
    }

    // ---- F08 A7: token mở khoá phải bị khoá vào ĐÚNG link đã phát ra nó -------------------------

    /**
     * <b>Ghim ranh giới bảo mật đắt nhất của file này.</b> Nếu {@code isUnlocked} tra theo
     * {@code tokenHash} một mình thay vì theo cặp {@code (linkId, tokenHash)}, thì mật khẩu của chính
     * mình mở được portal của khách hàng khác. Đây đúng là lỗ hổng F08 Giai đoạn F tìm ra ở đường
     * guest-identity, qua một cửa khác.
     */
    @Test
    void anUnlockTokenForOneLinkNeverOpensAnotherLink() {
        String ip = isolatedIp();
        String linkA = protectedLink();
        String linkB = protectedLink();

        String unlockForA = authService.unlock(linkA, PASSPHRASE, ip);

        assertEquals(ErrorCode.PORTAL_PASSPHRASE_REQUIRED,
                codeOf(() -> authService.resolveShareToken(linkB, false, ip, unlockForA)),
                "token mở khoá của link A không được thoả cổng của link B");
    }

    // ---- /unlock: ba nhánh lỗi ------------------------------------------------------------------

    /**
     * OC B5 (OPEN_ITEMS Q1, Q-OC-5 = b, 2026-09-17): bucket theo tokenHash dùng chung ⇒ ai cầm link gửi 5 lượt sai là khoá được
     * khách thật. Nay (token, IP) 5/phút + trần chung 20/phút theo token.
     */
    @Test
    void fiveWrongGuessesFromOneIpDoNotLockOutTheClientOnAnotherIp() {
        String token = protectedLink();
        String attacker = isolatedIp();
        for (int i = 0; i < 5; i++) {
            assertEquals(ErrorCode.PORTAL_PASSPHRASE_INCORRECT, codeOf(() -> authService.unlock(token, "sai", attacker)));
        }
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, codeOf(() -> authService.unlock(token, "sai", attacker)));

        assertNotNull(authService.unlock(token, PASSPHRASE, isolatedIp()));
    }

    @Test
    void thePerTokenCapStillStopsADistributedGuessingRun() {
        String token = protectedLink();
        for (int i = 0; i < 20; i++) {
            String ip = isolatedIp();
            assertEquals(ErrorCode.PORTAL_PASSPHRASE_INCORRECT, codeOf(() -> authService.unlock(token, "sai", ip)));
        }
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, codeOf(() -> authService.unlock(token, PASSPHRASE, isolatedIp())));
    }

    @Test
    void theWrongPassphraseIsRejected() {
        String token = protectedLink();
        assertEquals(ErrorCode.PORTAL_PASSPHRASE_INCORRECT,
                codeOf(() -> authService.unlock(token, "sai-mat-khau", isolatedIp())));
    }

    /**
     * Link KHÔNG đặt mật khẩu trả CÙNG mã với "mật khẩu sai" — cố ý. Một mã riêng ("link này không cần
     * mật khẩu") biến endpoint thành máy dò: ai cầm token cũng biết link nào được bảo vệ mà không cần
     * đoán đúng mật khẩu nào.
     */
    @Test
    void unlockingALinkThatHasNoPassphraseIsIndistinguishableFromAWrongPassphrase() {
        Profile p = newProfile();
        String token = newLink(newClient(p.getId()), p.getId(), null);

        assertEquals(ErrorCode.PORTAL_PASSPHRASE_INCORRECT,
                codeOf(() -> authService.unlock(token, PASSPHRASE, isolatedIp())));
    }

    @Test
    void unlockingATokenThatDoesNotExistFallsIntoTheUniform404() {
        String bogus = UUID.randomUUID().toString().replace("-", "");
        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE,
                codeOf(() -> authService.unlock(bogus, PASSPHRASE, isolatedIp())));
    }

    // ---- Thứ tự nhánh: uniform-404 phải chạy TRƯỚC cổng mật khẩu --------------------------------

    /**
     * <b>Ghim vị trí của cổng trong chuỗi kiểm, không chỉ sự tồn tại của nó.</b> Một link đã thu hồi
     * phải trả 404 <i>đồng nhất</i>, KHÔNG phải 401 "cần mật khẩu" — nếu cổng mật khẩu bị dời lên trước
     * các kiểm định kia, mã 401 trở thành công cụ dò xem token nào có thật.
     */
    @Test
    void aRevokedProtectedLinkStillReturnsTheUniform404NotAPassphrasePrompt() {
        Profile p = newProfile();
        Integer client = newClient(p.getId());
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(client)
                .profileId(p.getId())
                .passphraseHash(passwordEncoder.encode(PASSPHRASE))
                .revokedAt(LocalDateTime.now().minusMinutes(1))
                .createdAt(LocalDateTime.now())
                .build());

        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE,
                codeOf(() -> authService.resolveShareToken(raw, false, isolatedIp(), null)));
        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE,
                codeOf(() -> authService.unlock(raw, PASSPHRASE, isolatedIp())));
    }

    /**
     * <b>A11 phải áp ở CẢ HAI đường, không chỉ ở cổng.</b> Bản đầu của {@code unlock()} tự viết một phép
     * kiểm A11 riêng bằng {@code resolveCanonicalClientId} — trông tương đương nhưng yếu hơn thật, vì
     * {@code findByIdAndProfileId} bên dưới nó KHÔNG lọc {@code deletedAt}. Kết quả: cổng chặn, nhưng
     * {@code /unlock} vẫn phát token và vẫn ghi hàng vào DB cho một link đã chết. Test này ghim cả hai
     * đường cùng lúc để chúng không lệch nhau lần nữa.
     */
    @Test
    void aSoftDeletedClientClosesBothTheGateAndTheUnlockEndpoint() {
        Profile p = newProfile();
        Integer client = newClient(p.getId());
        String token = newLink(client, p.getId(), PASSPHRASE);
        softDeleteClient(client);

        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE,
                codeOf(() -> authService.resolveShareToken(token, false, isolatedIp(), null)),
                "cổng phải đóng khi client đã bị xoá mềm");
        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE,
                codeOf(() -> authService.unlock(token, PASSPHRASE, isolatedIp())),
                "/unlock cũng phải đóng — đúng mật khẩu vẫn KHÔNG được phát token cho link đã chết");
    }

    // ---- TTL + janitor --------------------------------------------------------------------------

    /**
     * Token mở khoá hết hạn ⇒ khách phải nhập lại mật khẩu. Đẩy {@code expiresAt} về quá khứ thay vì chờ
     * đồng hồ — {@code isUnlocked} lọc hạn ở Java, đúng lý do javadoc repository nêu khi cố ý KHÔNG lọc
     * hạn trong câu query.
     */
    @Test
    void anExpiredUnlockTokenStopsOpeningTheGate() {
        String ip = isolatedIp();
        String token = protectedLink();
        String unlockToken = authService.unlock(token, PASSPHRASE, ip);

        ClientShareLinkUnlock row = unlockRepository.findAll().stream()
                .filter(u -> u.getTokenHash().equals(PortalTokenHasher.hash(unlockToken)))
                .findFirst().orElseThrow();
        row.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        unlockRepository.save(row);

        assertEquals(ErrorCode.PORTAL_PASSPHRASE_REQUIRED,
                codeOf(() -> authService.resolveShareToken(token, false, ip, unlockToken)));
    }

    /** Janitor dọn đúng hàng hết hạn và KHÔNG đụng hàng còn sống. */
    @Test
    void theJanitorDeletesOnlyExpiredUnlockRows() {
        String ip = isolatedIp();
        String liveLink = protectedLink();
        String staleLink = protectedLink();

        String liveToken = authService.unlock(liveLink, PASSPHRASE, ip);
        String staleToken = authService.unlock(staleLink, PASSPHRASE, ip);

        ClientShareLinkUnlock stale = unlockRepository.findAll().stream()
                .filter(u -> u.getTokenHash().equals(PortalTokenHasher.hash(staleToken)))
                .findFirst().orElseThrow();
        stale.setExpiresAt(LocalDateTime.now().minusDays(2));
        unlockRepository.save(stale);

        janitor.purgeExpiredPortalUnlocks();

        assertTrue(unlockRepository
                        .findByClientShareLinkIdAndTokenHash(stale.getClientShareLinkId(),
                                PortalTokenHasher.hash(staleToken))
                        .isEmpty(),
                "hàng hết hạn phải bị xoá");
        assertNotNull(authService.resolveShareToken(liveLink, false, ip, liveToken).rootClientId());
    }
}
