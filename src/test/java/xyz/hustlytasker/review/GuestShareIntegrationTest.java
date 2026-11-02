package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.entity.ShareLinkUnlock;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.repository.ShareLinkUnlockRepository;
import xyz.hustlytasker.review.scheduler.GuestShareJanitor;
import xyz.hustlytasker.review.service.GuestSessionService;
import xyz.hustlytasker.review.util.GuestTokenGenerator;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F08 Giai đoạn B: B2 (gate), B3 (unlock), B4 (identity), B5 (resolveGuestForWrite — no controller
 * yet, tested by calling the service directly, same shape {@code TeamReviewStatusIntegrationTest} uses
 * for bridge assertions that have no HTTP surface of their own).
 *
 * <p>No {@code @AuthenticationPrincipal}/JWT anywhere in this file, deliberately — every request here
 * is an anonymous guest, exactly the surface being tested.
 */
class GuestShareIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkUnlockRepository shareLinkUnlockRepository;
    @Autowired private GuestSessionRepository guestSessionRepository;
    @Autowired private GuestSessionService guestSessionService;
    @Autowired private GuestShareJanitor guestShareJanitor;

    private static final String BASE = "/api/v1/review/share/";

    // ---- fixtures ------------------------------------------------------------------------------

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
    }

    private User newUser() {
        String username = "creator_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    /**
     * Mỗi lời gọi một IP riêng — mọi limiter của cụm khách key theo IP và cả file dùng chung một Redis. Bộ đếm, không ngẫu
     * nhiên — bốc trùng IP mà test rate limit đã đốt cạn là đỏ giả 429 (`OPEN_ITEMS` N37).
     */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_IP = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "198.51." + (100 + n / 250) + "." + (1 + n % 250);
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor fromIp(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private ShareLink newShareLink(Workspace workspace, User creator, String slug) {
        return shareLinkRepository.save(ShareLink.builder()
                .slug(slug).workspaceId(workspace.getId()).createdById(creator.getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).showAllVersions(false)
                .build());
    }

    // ================================================================================ B2: gate

    @Test
    void gateOnUnknownSlugReturnsUnavailable() throws Exception {
        mockMvc.perform(get(BASE + "does-not-exist/gate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNAVAILABLE"));
    }

    // Msg#5: not_found và revoked PHẢI render CÙNG kết quả — không được phân biệt được qua status,
    // đúng bài học §5.6(a) (không tách 2 ErrorCode/HTTP status khác nhau như A17 đề xuất ban đầu).
    @Test
    void gateOnRevokedSlugReturnsTheSameUnavailableAsNotFound() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink revoked = newShareLink(workspace, creator, "revoked-" + UUID.randomUUID());
        revoked.setRevokedAt(LocalDateTime.now());
        shareLinkRepository.save(revoked);

        mockMvc.perform(get(BASE + revoked.getSlug() + "/gate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNAVAILABLE"));
    }

    /**
     * <b>Quyết định của user 2026-08-26</b> (HISTORY_WORK_LOG §15.2): workspace vào thùng rác thì link
     * {@code /r/} đã phát cho khách <b>chết ngay</b>, không đợi hard-delete.
     *
     * <p>Và chết dưới đúng cái vỏ của not_found/revoked, không phải một mã riêng: khách là người
     * ngoài tổ chức, nên "workspace của công ty này vừa bị xoá" không được rò ra ngoài. Cùng luật
     * msg#5 đã gộp not_found với revoked.
     */
    @Test
    void gateOnASlugWhoseWorkspaceIsInTheTrashLooksExactlyLikeARevokedOne() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink share = newShareLink(workspace, creator, "s-" + UUID.randomUUID());
        String ip = isolatedIp();

        // Đối chứng: trước khi xoá thì cổng mở bình thường. Thiếu vế này, test vẫn xanh kể cả khi
        // link chết vì một lý do hoàn toàn khác.
        mockMvc.perform(get(BASE + share.getSlug() + "/gate").with(fromIp(ip)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OK"));

        workspace.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.save(workspace);

        mockMvc.perform(get(BASE + share.getSlug() + "/gate").with(fromIp(ip)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNAVAILABLE"))
                // Không cờ nào của link được trả ra ở trạng thái UNAVAILABLE — cùng khuôn revoked.
                .andExpect(jsonPath("$.data.allowComments").doesNotExist());
    }

    /** Nửa còn lại: mọi đường GHI của khách cũng phải đóng, không chỉ màn hình cổng. */
    @Test
    void everyGuestWritePathIsClosedOnceTheWorkspaceIsInTheTrash() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink share = newShareLink(workspace, creator, "s-" + UUID.randomUUID());
        String ip = isolatedIp();

        workspace.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.save(workspace);

        mockMvc.perform(post(BASE + share.getSlug() + "/identity")
                        .with(csrf()).with(fromIp(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("name", "Khách", "email", "khach-" + UUID.randomUUID() + "@example.com"))))
                .andExpect(jsonPath("$.code").value(1159));

        // Giai đoạn D cũng thừa hưởng cùng cổng đó, không phải nhờ một lệnh kiểm riêng.
        mockMvc.perform(post(BASE + share.getSlug() + "/subscribe/request-pin")
                        .with(csrf()).with(fromIp(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("email", "khach-" + UUID.randomUUID() + "@example.com"))))
                .andExpect(jsonPath("$.code").value(1159));
    }

    @Test
    void aNameIsEnoughToBeSomeoneOnAPlainLink() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink share = newShareLink(workspace, creator, "name-only-" + UUID.randomUUID());

        mockMvc.perform(post(BASE + share.getSlug() + "/identity")
                        .with(csrf()).with(fromIp("198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Khách"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.guestToken").isNotEmpty())
                .andExpect(jsonPath("$.data.name").value("Khách"));
    }

    @Test
    void anAddressGivenAnywayStillHasToBeOne() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink share = newShareLink(workspace, creator, "bad-email-" + UUID.randomUUID());

        mockMvc.perform(post(BASE + share.getSlug() + "/identity")
                        .with(csrf()).with(fromIp("198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Khách", "email", "not-an-address"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void gateOnExpiredSlugReturnsExpired() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink expired = newShareLink(workspace, creator, "expired-" + UUID.randomUUID());
        expired.setExpiresAt(LocalDateTime.now().minusDays(1));
        shareLinkRepository.save(expired);

        mockMvc.perform(get(BASE + expired.getSlug() + "/gate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("EXPIRED"));
    }

    @Test
    void gateOnPasswordProtectedSlugWithoutUnlockTokenReturnsPasswordRequired() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink locked = newShareLink(workspace, creator, "locked-" + UUID.randomUUID());
        locked.setPasswordHash(passwordEncoder.encode("secret123"));
        shareLinkRepository.save(locked);

        mockMvc.perform(get(BASE + locked.getSlug() + "/gate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PASSWORD_REQUIRED"))
                .andExpect(jsonPath("$.data.allowComments").doesNotExist());
    }

    @Test
    void gateOnOpenSlugReturnsOkWithFlagsAndBumpsViewCount() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink open = newShareLink(workspace, creator, "open-" + UUID.randomUUID());

        mockMvc.perform(get(BASE + open.getSlug() + "/gate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OK"))
                .andExpect(jsonPath("$.data.allowComments").value(true))
                .andExpect(jsonPath("$.data.allowDownload").value(false))
                .andExpect(jsonPath("$.data.showAllVersions").value(false));

        ShareLink reloaded = shareLinkRepository.findById(open.getId()).orElseThrow();
        assertEquals(1, reloaded.getViewCount());
        assertNotNull(reloaded.getLastViewedAt());
    }

    // F08-2: một lượt ĐỌC của khách lạ không được đóng dấu `updatedAt` như một lần admin SỬA.
    // `ShareLink extends BaseEntity` + AuditingEntityListener làm đúng chuyện đó với mọi update đi qua
    // persistence context; bulk update (ShareLinkRepository.recordView) không đi qua entity listener.
    //
    // Đọc updatedAt từ DB ở CẢ HAI đầu (không so với giá trị in-memory lúc save): cột là
    // timestamp(3), giá trị in-memory còn nguyên nanosecond — so lệch nhau sẽ đỏ vì làm tròn, không
    // phải vì lỗi thật.
    //
    // Assert viewCount++ đi kèm là ĐỐI CHỨNG trong chính test này: thiếu nó, một bản vá "bỏ luôn câu
    // ghi" cũng làm assert updatedAt xanh.
    @Test
    void gateDoesNotStampUpdatedAtWhenAGuestMerelyViewsTheLink() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink open = newShareLink(workspace, creator, "no-audit-" + UUID.randomUUID());

        ShareLink before = shareLinkRepository.findById(open.getId()).orElseThrow();
        LocalDateTime updatedAtBefore = before.getUpdatedAt();
        assertNotNull(updatedAtBefore);

        mockMvc.perform(get(BASE + open.getSlug() + "/gate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OK"));

        ShareLink after = shareLinkRepository.findById(open.getId()).orElseThrow();
        assertEquals(updatedAtBefore, after.getUpdatedAt());
        assertEquals(before.getViewCount() + 1, after.getViewCount()); // đối chứng: có ghi thật.
    }

    // F08-4: /gate là endpoint guest duy nhất từng không có limiter, và là cái duy nhất ghi DB mỗi
    // lần trả OK. Dùng IP RIÊNG cho test này: limiter key theo IP, mà mọi request MockMvc khác trong
    // file đều đến từ 127.0.0.1 — không tách IP ra thì test này đốt sạch bucket dùng chung và làm
    // những test chạy sau nó ăn 429 một cách ngẫu nhiên.
    //
    // Slug không tồn tại là cố ý: limiter chạy TRƯỚC resolveGate nên vẫn tính lượt, mà mỗi lượt chỉ
    // tốn một câu SELECT thay vì một lượt ghi.
    @Test
    void gateIsRateLimitedPerIpAfterSixtyRequestsPerMinute() throws Exception {
        String isolatedIp = isolatedIp();

        for (int i = 0; i < 60; i++) {
            mockMvc.perform(get(BASE + "rl-probe-" + UUID.randomUUID() + "/gate")
                            .with(request -> {
                                request.setRemoteAddr(isolatedIp);
                                return request;
                            }))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("UNAVAILABLE"));
        }
        mockMvc.perform(get(BASE + "rl-probe-" + UUID.randomUUID() + "/gate")
                        .with(request -> {
                            request.setRemoteAddr(isolatedIp);
                            return request;
                        }))
                .andExpect(status().isTooManyRequests());
    }

    // ================================================================================ B3: unlock

    @Test
    void unlockWithWrongPasswordIsForbidden() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink locked = newShareLink(workspace, creator, "unlock-wrong-" + UUID.randomUUID());
        locked.setPasswordHash(passwordEncoder.encode("secret123"));
        shareLinkRepository.save(locked);

        mockMvc.perform(post(BASE + locked.getSlug() + "/unlock")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "wrong"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1162));
    }

    @Test
    void unlockWithCorrectPasswordMintsATokenThatMakesTheGateOk() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink locked = newShareLink(workspace, creator, "unlock-ok-" + UUID.randomUUID());
        locked.setPasswordHash(passwordEncoder.encode("secret123"));
        shareLinkRepository.save(locked);

        String body = mockMvc.perform(post(BASE + locked.getSlug() + "/unlock")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "secret123"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unlockToken").exists())
                .andReturn().getResponse().getContentAsString();
        String token = objectMapper.readTree(body).get("data").get("unlockToken").asText();

        // Token thô KHÔNG bao giờ được lưu — chỉ sha256 của nó (A2/A3/A8).
        // F08-9: assert cũ là `!hash.equals(token)`, chỉ chứng minh "khác chuỗi thô" — một bản cài
        // đặt lưu token+"x", lưu token đảo ngược, hay lưu MD5 đều xanh. So thẳng với sha256 mới đúng
        // là thứ câu comment trên đang tuyên bố.
        //
        // F08-13: lọc theo shareLinkId, KHÔNG phải findAll().size()==1. Bản cũ khẳng định cả BẢNG chỉ
        // có đúng 1 dòng — nó xanh chỉ vì đây từng là test DUY NHẤT ghi vào ShareLinkUnlock. Ba test
        // mới của lượt vá này (F08-5/F08-7/F08-8) cùng dùng chung một Postgres container, và assert
        // đó đỏ ngay ("expected: <1> but was: <4>") dù code sản phẩm hoàn toàn đúng.
        var storedForThisShare = shareLinkUnlockRepository.findAll().stream()
                .filter(u -> u.getShareLinkId().equals(locked.getId()))
                .toList();
        assertEquals(1, storedForThisShare.size());
        assertEquals(GuestTokenGenerator.hash(token), storedForThisShare.get(0).getTokenHash());

        mockMvc.perform(get(BASE + locked.getSlug() + "/gate").header("X-Share-Unlock-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OK"));
    }

    // F08-7: A7 namespacing cho UNLOCK token — nửa canh MẬT KHẨU, trước đây không có test nào (chỉ
    // guest token của B5 có, xem test cuối file). `isUnlocked` tra findByShareLinkIdAndTokenHash nên
    // token mint cho A phải vô nghĩa trên B; một lần refactor sang findByTokenHash "cho gọn" sẽ vòng
    // qua mật khẩu của MỌI link mà suite vẫn xanh nếu thiếu case này.
    @Test
    void anUnlockTokenMintedForOneShareDoesNotUnlockAnother() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink shareA = newShareLink(workspace, creator, "ns-a-" + UUID.randomUUID());
        shareA.setPasswordHash(passwordEncoder.encode("secret-a"));
        shareLinkRepository.save(shareA);
        ShareLink shareB = newShareLink(workspace, creator, "ns-b-" + UUID.randomUUID());
        shareB.setPasswordHash(passwordEncoder.encode("secret-b"));
        shareLinkRepository.save(shareB);

        String body = mockMvc.perform(post(BASE + shareA.getSlug() + "/unlock")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "secret-a"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String tokenForA = objectMapper.readTree(body).get("data").get("unlockToken").asText();

        // Đối chứng: token này THẬT SỰ mở được A — nếu không, case dưới xanh vì lý do sai.
        mockMvc.perform(get(BASE + shareA.getSlug() + "/gate").header("X-Share-Unlock-Token", tokenForA))
                .andExpect(jsonPath("$.data.status").value("OK"));

        mockMvc.perform(get(BASE + shareB.getSlug() + "/gate").header("X-Share-Unlock-Token", tokenForA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PASSWORD_REQUIRED"));
    }

    // F08-8: TTL của unlock token (`app.review.share.unlock-ttl-hours`, mặc định 24h) chưa từng được
    // test hết hạn. Không đợi 24h và không cần override Clock: ghi thẳng một ShareLinkUnlock có
    // expiresAt trong quá khứ qua repository — đúng cách gateOnExpiredSlugReturnsExpired đang làm với
    // ShareLink.expiresAt.
    @Test
    void anExpiredUnlockTokenNoLongerOpensTheGate() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink locked = newShareLink(workspace, creator, "unlock-expired-" + UUID.randomUUID());
        locked.setPasswordHash(passwordEncoder.encode("secret123"));
        shareLinkRepository.save(locked);

        String rawToken = "expired-token-" + UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now();
        shareLinkUnlockRepository.save(ShareLinkUnlock.builder()
                .shareLinkId(locked.getId())
                .tokenHash(GuestTokenGenerator.hash(rawToken))
                .expiresAt(now.minusHours(1))
                .createdAt(now.minusHours(25))
                .build());

        mockMvc.perform(get(BASE + locked.getSlug() + "/gate").header("X-Share-Unlock-Token", rawToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PASSWORD_REQUIRED"));
    }

    // F08-5: janitor dọn ShareLinkUnlock hết hạn — lời hứa đã ghi trong V8__guest_share_extensions.sql
    // ("Janitor-friendly: a future cleanup...") nhưng chưa ai viết cho tới vòng review 5.
    // Hàng CÒN HẠN là đối chứng: một câu DELETE quét sạch bảng cũng làm nửa đầu của test này xanh.
    @Test
    void janitorDeletesExpiredUnlockRowsAndKeepsLiveOnes() {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink locked = newShareLink(workspace, creator, "janitor-" + UUID.randomUUID());
        LocalDateTime now = LocalDateTime.now();

        ShareLinkUnlock expired = shareLinkUnlockRepository.save(ShareLinkUnlock.builder()
                .shareLinkId(locked.getId()).tokenHash("hash-expired-" + UUID.randomUUID())
                .expiresAt(now.minusHours(1)).createdAt(now.minusHours(25)).build());
        ShareLinkUnlock live = shareLinkUnlockRepository.save(ShareLinkUnlock.builder()
                .shareLinkId(locked.getId()).tokenHash("hash-live-" + UUID.randomUUID())
                .expiresAt(now.plusHours(23)).createdAt(now).build());

        guestShareJanitor.purgeExpiredShareLinkUnlocks();

        assertTrue(shareLinkUnlockRepository.findById(expired.getId()).isEmpty());
        assertTrue(shareLinkUnlockRepository.findById(live.getId()).isPresent());
    }

    // ---- OC B5 (OPEN_ITEMS Q1, Q-OC-5 = b, 2026-09-17): bucket (slug, IP) 5/phút + trần chung 20/phút theo slug + 20/phút theo IP

    private org.springframework.test.web.servlet.ResultActions unlockFrom(ShareLink share, String ip, String password) throws Exception {
        return mockMvc.perform(post(BASE + share.getSlug() + "/unlock")
                .with(csrf()).with(fromIp(ip))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("password", password))));
    }

    private ShareLink newLockedShare(String prefix) {
        ShareLink locked = newShareLink(newWorkspace(), newUser(), prefix + UUID.randomUUID());
        locked.setPasswordHash(passwordEncoder.encode("secret123"));
        return shareLinkRepository.save(locked);
    }

    /** Trước bản vá bucket chỉ theo slug: ai cầm link gửi 5 lượt sai là khoá được khách thật ở IP khác. */
    @Test
    void unlock_fiveWrongGuessesFromOneIp_doNotLockOutAGuestOnAnotherIp() throws Exception {
        ShareLink locked = newLockedShare("unlock-oc-b5-dos-");
        String attacker = isolatedIp();
        for (int i = 0; i < 5; i++) {
            unlockFrom(locked, attacker, "wrong").andExpect(status().isForbidden());
        }
        unlockFrom(locked, attacker, "wrong").andExpect(status().isTooManyRequests());

        unlockFrom(locked, isolatedIp(), "secret123")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unlockToken").isNotEmpty());
    }

    /** Trần chung theo link vẫn chặn đoán phân tán: 20 lượt từ 20 IP, lượt 21 từ IP mới ⇒ 429. */
    @Test
    void unlock_perLinkCapStillStopsADistributedGuessingRun() throws Exception {
        ShareLink locked = newLockedShare("unlock-oc-b5-cap-");
        for (int i = 0; i < 20; i++) {
            unlockFrom(locked, isolatedIp(), "wrong").andExpect(status().isForbidden());
        }
        unlockFrom(locked, isolatedIp(), "secret123").andExpect(status().isTooManyRequests());
    }

    /** Một IP quét nhiều link: trần 20/phút theo IP (cùng con số của portal) chặn trước khi đốt hết hạn mức của link thứ năm. */
    @Test
    void unlock_oneIpIsCappedAcrossLinks() throws Exception {
        String scanner = isolatedIp();
        for (int link = 0; link < 4; link++) {
            ShareLink share = newLockedShare("unlock-oc-b5-ip-" + link + "-");
            for (int i = 0; i < 5; i++) {
                unlockFrom(share, scanner, "wrong").andExpect(status().isForbidden());
            }
        }
        unlockFrom(newLockedShare("unlock-oc-b5-ip-5-"), scanner, "wrong").andExpect(status().isTooManyRequests());
    }

    // Msg#11: "limitDb 5/60s failClosed" — keyed theo slug (B3 quyết định), không theo IP.
    @Test
    void unlockIsRateLimitedAfterFiveAttemptsPerMinute() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink locked = newShareLink(workspace, creator, "unlock-rl-" + UUID.randomUUID());
        locked.setPasswordHash(passwordEncoder.encode("secret123"));
        shareLinkRepository.save(locked);

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post(BASE + locked.getSlug() + "/unlock")
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("password", "wrong"))))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(post(BASE + locked.getSlug() + "/unlock")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "secret123"))))
                .andExpect(status().isTooManyRequests());
    }

    // ================================================================================ B4: identity

    @Test
    void createIdentityPersistsAGuestSessionAndReturnsTheRawTokenOnce() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink open = newShareLink(workspace, creator, "identity-ok-" + UUID.randomUUID());

        String body = mockMvc.perform(post(BASE + open.getSlug() + "/identity")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Khách Test", "email", "guest@example.com"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.guestToken").exists())
                .andExpect(jsonPath("$.data.name").value("Khách Test"))
                .andReturn().getResponse().getContentAsString();
        String token = objectMapper.readTree(body).get("data").get("guestToken").asText();

        GuestSession saved = guestSessionRepository.findAll().stream()
                .filter(s -> s.getShareLinkId().equals(open.getId())).findFirst().orElseThrow();
        assertEquals("guest@example.com", saved.getEmail());
        assertNotNull(saved.getFirstSeenAt());
        assertEquals(GuestTokenGenerator.hash(token), saved.getTokenHash()); // F08-9, xem test unlock.
    }

    @Test
    void createIdentityRejectsMissingName() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink open = newShareLink(workspace, creator, "identity-bad-" + UUID.randomUUID());

        mockMvc.perform(post(BASE + open.getSlug() + "/identity")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", "khach@example.com"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createIdentityOnPasswordProtectedLinkWithoutUnlockTokenIsRejected() throws Exception {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink locked = newShareLink(workspace, creator, "identity-locked-" + UUID.randomUUID());
        locked.setPasswordHash(passwordEncoder.encode("secret123"));
        shareLinkRepository.save(locked);

        mockMvc.perform(post(BASE + locked.getSlug() + "/identity")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Sneaky", "email", "sneaky@example.com"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1161));
    }

    // ================================================================================ B5/A7: guard + namespacing

    @Test
    void resolveGuestForWriteAcceptsAnExistingSessionOrCreatesOneInlineButNeverBothSilently() {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink shareA = newShareLink(workspace, creator, "guard-a-" + UUID.randomUUID());
        ShareLink shareB = newShareLink(workspace, creator, "guard-b-" + UUID.randomUUID());

        GuestSessionService.IdentityResult identity =
                guestSessionService.createGuestSession(shareA.getId(), "Guest A", "a@example.com", "ua");

        // Đúng share, đúng token — session được TÁI SỬ DỤNG, không tạo dòng thứ hai.
        GuestSession resolved = guestSessionService.resolveGuestForWrite(
                shareA.getId(), identity.rawToken(), null, null, "ua");
        assertEquals(identity.guestSession().getId(), resolved.getId());
        assertEquals(1, guestSessionRepository.findAll().stream()
                .filter(s -> s.getShareLinkId().equals(shareA.getId())).count());

        // F08 A7: token của share A KHÔNG được chấp nhận trên share B, và không có inline info nên
        // phải ném GUEST_IDENTITY_REQUIRED (KHÔNG âm thầm tạo một session mới coi như ẩn danh).
        assertThrows(xyz.hustlytasker.common.exception.AppException.class, () ->
                guestSessionService.resolveGuestForWrite(shareB.getId(), identity.rawToken(), null, null, "ua"));

        // Không session, có inline info -> tạo mới.
        GuestSession inline = guestSessionService.resolveGuestForWrite(
                shareB.getId(), null, "Inline Guest", "inline@example.com", "ua");
        assertEquals("inline@example.com", inline.getEmail());

        // Không session, không inline info -> 401.
        assertThrows(xyz.hustlytasker.common.exception.AppException.class, () ->
                guestSessionService.resolveGuestForWrite(shareB.getId(), null, null, null, "ua"));
    }

    // F08-6 / V9: token GuestSession hết hạn phải hết tác dụng — trước V9 nó sống vĩnh viễn vì bảng
    // gốc không có cột hạn. Hết hạn xử lý y hệt "không tìm thấy": có inline info thì tạo session mới,
    // không có thì GUEST_IDENTITY_REQUIRED.
    //
    // Hàng hết hạn phải VẪN CÒN trong DB sau đó — đó là điểm mấu chốt của V9, không phải chi tiết phụ:
    // GuestSession là bản ghi tác giả của comment/quyết định, và hai FK của V1 baseline
    // (CommentReaction CASCADE, ReviewComment SET NULL + comment_author_xor) khiến việc xoá nó vừa phá
    // dữ liệu vừa nổ. Assert cuối cùng chính là thứ chặn một "janitor dọn GuestSession" ra đời sau này.
    @Test
    void anExpiredGuestSessionTokenStopsWorkingButItsRowSurvives() {
        Workspace workspace = newWorkspace();
        User creator = newUser();
        ShareLink share = newShareLink(workspace, creator, "guest-exp-" + UUID.randomUUID());

        GuestSessionService.IdentityResult identity =
                guestSessionService.createGuestSession(share.getId(), "Khách Hết Hạn", "exp@example.com", "ua");

        // Mặc định 30 ngày -> còn hạn, dùng được.
        assertEquals(identity.guestSession().getId(),
                guestSessionService.resolveGuestForWrite(share.getId(), identity.rawToken(), null, null, "ua").getId());

        // Đẩy hạn về quá khứ.
        GuestSession row = guestSessionRepository.findById(identity.guestSession().getId()).orElseThrow();
        row.setExpiresAt(LocalDateTime.now().minusDays(1));
        guestSessionRepository.save(row);

        // Token hết hạn + không inline info -> từ chối.
        assertThrows(xyz.hustlytasker.common.exception.AppException.class, () ->
                guestSessionService.resolveGuestForWrite(share.getId(), identity.rawToken(), null, null, "ua"));

        // Token hết hạn + CÓ inline info -> tạo session MỚI, không hồi sinh session cũ.
        GuestSession fresh = guestSessionService.resolveGuestForWrite(
                share.getId(), identity.rawToken(), "Khách Mới", "new@example.com", "ua");
        assertTrue(!fresh.getId().equals(identity.guestSession().getId()));

        // Hàng cũ VẪN CÒN — hết hạn không phải là xoá.
        assertTrue(guestSessionRepository.findById(identity.guestSession().getId()).isPresent());
    }
}
