package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.config.PortalProperties;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.entity.ClientShareLinkUnlock;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.repository.ClientShareLinkUnlockRepository;
import xyz.hustlytasker.portal.service.ClientShareLinkAuthService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * F09 B5 — cổng của client portal (msg#2–7).
 *
 * <p><b>Đây là chỗ DUY NHẤT áp A11.</b> Mọi endpoint của khách, kể cả những cái chưa viết, đều phải đi qua
 * {@link #resolveShareToken} nên tự động thừa hưởng luật "client bị xoá thì link chết ngay". Đó chính là
 * bài học {@code GuestShareGateServiceImpl.workspaceIsLive} của F08 Giai đoạn F: một luật cài ở một chỗ thì
 * không quên được, một luật rải ở tám chỗ thì lần thứ chín sẽ quên. Đừng sao chép phép kiểm này ra ngoài.
 *
 * <p><b>KHÔNG có {@code @Transactional} ở method chính.</b> Đường đọc thuần (recordAccess=false) không được
 * mở transaction ghi — F08-3 đã trả giá đúng chỗ này. Chỉ nhánh đếm lượt truy cập mới cần, và transaction
 * đó do chính câu query mang theo, không do vòng gọi.
 *
 * <p><b>H7 (2026-09-03) — cổng mật khẩu của link, vá sau 8 feature.</b> {@code passphraseHash} có mặt
 * trong {@code V1__baseline.sql} và được map từ F09, nhưng <b>không dòng code nào đọc nó</b>: một link
 * đặt mật khẩu hoạt động y hệt link không đặt, suốt từ F09 tới F16. Ba SVG của F09 không vẽ luồng nhập
 * mật khẩu nào (khác F08, vốn có hẳn cụm {@code /unlock}), nên §1.1 cấm đoán hình dạng và mục này bị
 * hoãn — cho tới khi bảng giá 2026-09-02 <b>bán</b> tính năng đó trên cả ba gói (BG1). Cổng nay nằm ở
 * ĐÚNG chỗ đã dành sẵn cho loại luật này: {@link #resolveShareToken}, một chỗ duy nhất.
 *
 * <p><b>F15 Giai đoạn C — hai bản vá cho hai gap của checklist §0:</b> (1) {@link #resolveCanonicalClientId}
 * đi bộ chuỗi {@code mergedIntoId} tới client chính tắc còn sống thay vì 404 ngay khi client gốc đã bị gộp
 * (state diagram annotation #2 — "Client MERGED vẫn được honor bằng cách đi theo mergedIntoId"); (2) msg#47's
 * per-token rate limiter ({@code isPortalShareTokenAllowed}, minted Giai đoạn B) nay được gọi thật, cùng vị
 * trí "valid branch" của cụm 4.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientShareLinkAuthServiceImpl implements ClientShareLinkAuthService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    // Giới hạn số bước đi theo mergedIntoId trước khi coi chuỗi là hỏng (vòng lặp dữ liệu) và 404 —
    // không có bằng chứng nào trong schema/diagram về độ sâu chuỗi gộp thật, 10 đủ rộng cho mọi trường hợp
    // hợp lý mà vẫn chặn được một vòng lặp vô hạn nếu dữ liệu bị hỏng tay.
    private static final int MAX_MERGE_CHAIN_HOPS = 10;

    private final ClientShareLinkRepository shareLinkRepository;
    private final ClientShareLinkUnlockRepository unlockRepository;
    private final ClientRepository clientRepository;
    private final WorkspaceRepository workspaceRepository;
    private final RateLimitService rateLimitService;
    private final PasswordEncoder passwordEncoder;
    private final PortalProperties portalProperties;
    private final Clock clock;

    @Override
    public ShareLinkScope resolveShareToken(String rawToken, boolean recordAccess, String ipAddress,
                                           String unlockToken) {
        // msg#3 — limitDb per IP. Vượt trần rơi vào ĐÚNG nhánh uniform failure như token sai (msg#4-5),
        // không phải 429. Xem javadoc của interface về lý do và về chỗ cụm 5 làm ngược lại.
        if (!rateLimitService.isPortalGateAllowed(ipAddress)) {
            log.debug("portal.gate.rate_limited ip={}", ipAddress);
            throw unavailable();
        }

        // Chặn sớm trước khi chạm DB: token sai định dạng là một nhánh của cùng alt đó.
        if (!PortalTokenHasher.isWellFormed(rawToken)) {
            throw unavailable();
        }

        ClientShareLink link = shareLinkRepository.findByTokenHash(PortalTokenHasher.hash(rawToken))
                .orElseThrow(ClientShareLinkAuthServiceImpl::unavailable);

        LocalDateTime now = LocalDateTime.now(clock);
        if (link.getRevokedAt() != null) {
            throw unavailable();
        }
        if (link.getExpiresAt() != null && link.getExpiresAt().isBefore(now)) {
            throw unavailable();
        }

        // ---- A11, một chỗ duy nhất ----
        LiveScope live = requireLiveScope(link);
        List<Client> scopeClients = live.scopeClients();
        Integer effectiveClientId = live.effectiveClientId();

        // msg#47 (§0 gap #1) — lớp giới hạn THỨ HAI theo tokenHash, đặt SAU khi token đã qua mọi kiểm định
        // tính hợp lệ (đúng vị trí "valid branch" của cụm 4, khác msg#44's per-IP đặt sớm ở đầu method).
        // Thất bại rơi vào CÙNG uniform 404 như per-IP — rate-limit không được phân biệt được với "token
        // không tồn tại" (nguyên tắc javadoc RateLimitService.isPortalShareTokenAllowed).
        if (!rateLimitService.isPortalShareTokenAllowed(link.getTokenHash())) {
            log.debug("portal.gate.token_rate_limited shareLinkId={}", link.getId());
            throw unavailable();
        }

        // ---- H7: cổng mật khẩu, một chỗ duy nhất ----
        // VỊ TRÍ LÀ MỘT PHẦN CỦA THIẾT KẾ, đừng dời lên trên. Mọi nhánh "uniform failure" của msg#4-5
        // (token bịa, revoke, hết hạn, client chết, rate limit) đã chạy XONG ở trên và đã đậu, nên tới
        // được dòng này nghĩa là người gọi chắc chắn cầm một token thật của một link còn sống. Chỉ khi
        // đó mới an toàn để nói một câu KHÁC 404 — nếu kiểm mật khẩu đứng trước những kiểm kia, mã 401
        // sẽ trở thành công cụ dò xem token nào có thật.
        // VX-R08: the brand's own rule. A link that should carry a password but doesn't is simply not a working
        // link — answered with the same uniform 404 as a revoked one, since asking for a password nobody set would
        // be a dead end for the client.
        if (link.getPassphraseHash() == null && requiresLinkPassword(scopeClients, effectiveClientId)) {
            log.debug("portal.gate.brand_requires_password shareLinkId={}", link.getId());
            throw unavailable();
        }
        if (link.getPassphraseHash() != null && !isUnlocked(link.getId(), unlockToken, now)) {
            log.debug("portal.gate.passphrase_required shareLinkId={}", link.getId());
            throw new AppException(ErrorCode.PORTAL_PASSPHRASE_REQUIRED);
        }

        Set<Integer> clientIds = scopeClients.stream()
                .map(Client::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        // msg#6 `workspace.findMany` — "period" mà wizard cho khách chọn (msg#39 "Invalid period").
        // Chỉ Workspace ACTIVE: một workspace trong thùng rác không được hiện ra cho khách chọn, cùng
        // tinh thần quyết định ✦ của F08.
        Set<String> workspaceIds = workspaceRepository
                .findByProfileIdAndStatus(link.getProfileId(), WorkspaceStatus.ACTIVE)
                .stream()
                .map(Workspace::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        if (recordAccess) {
            // Bulk update, và transaction do CHÍNH câu query mang theo — xem javadoc recordAccess.
            // Gọi thẳng qua proxy của repository; bọc lại trong một method protected của class này sẽ
            // là tự-gọi và proxy AOP không bao giờ chạy (lỗi #3 của F06).
            shareLinkRepository.recordAccess(link.getId(), now);
            // msg#12 "audit share_link.accessed" — nguyên văn diagram, chỉ khi đây là một lượt "mở
            // portal" thật (recordAccess=true), không phải mọi lần resolve lại token ở các action sau.
            AUDIT_LOG.info("event=PORTAL_SHARE_LINK_ACCESSED shareLinkId={} clientId={} ip={}",
                    link.getId(), link.getClientId(), ipAddress);
        }

        return new ShareLinkScope(
                link.getId(),
                effectiveClientId,
                link.getProfileId(),
                clientIds,
                workspaceIds,
                link.isCanApprove(),
                link.isAllowDownload(),
                link.isAllowVideoComments(),
                link.isShowAllVersions());
    }

    /**
     * H7 — đổi mật khẩu lấy token mở khoá. Xem javadoc interface về ba mã lỗi và vì sao "link không đặt
     * mật khẩu" cũng trả {@code PORTAL_PASSPHRASE_INCORRECT}.
     *
     * <p><b>{@code @Transactional} ở ĐÂY thì đúng, khác {@link #resolveShareToken} vốn cố ý không có.</b>
     * Method này luôn INSERT một dòng ở nhánh thành công — nó là đường ghi thật sự, không phải đường đọc
     * mà F08-3 đã trả giá vì bọc transaction thừa.
     */
    @Override
    @Transactional
    public String unlock(String rawToken, String passphrase, String ipAddress) {
        // Bucket theo IP TRƯỚC: nó là thứ duy nhất chặn được quét diện rộng, và nó không cần biết token
        // nào cả — kiểm sớm nghĩa là kẻ quét không mua được một câu SELECT miễn phí cho mỗi lần thử.
        // 429 chứ không 404, xem javadoc RateLimitService.isPortalUnlockAllowed.
        if (!rateLimitService.isPortalUnlockIpAllowed(ipAddress)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        if (!PortalTokenHasher.isWellFormed(rawToken)) {
            throw unavailable();
        }

        String tokenHash = PortalTokenHasher.hash(rawToken);
        // Bucket THỨ HAI, theo tokenHash — đây là cái thật sự chống đoán mật khẩu (5/phút, đúng con số
        // msg#11 của F08 B3). Đặt sau khi đã băm nhưng TRƯỚC khi tra DB, cùng lý do trên.
        if (!rateLimitService.isPortalUnlockAllowed(tokenHash, ipAddress)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        ClientShareLink link = shareLinkRepository.findByTokenHash(tokenHash)
                .orElseThrow(ClientShareLinkAuthServiceImpl::unavailable);

        LocalDateTime now = LocalDateTime.now(clock);
        if (link.getRevokedAt() != null) {
            throw unavailable();
        }
        if (link.getExpiresAt() != null && link.getExpiresAt().isBefore(now)) {
            throw unavailable();
        }
        // A11 cũng phải áp ở đây, KHÔNG chỉ ở resolveShareToken: một client đã bị xoá thì không được
        // phát thêm token mở khoá nào nữa. Bỏ dòng này ra thì cổng vẫn đóng (resolveShareToken chặn),
        // nhưng ta sẽ đang ghi hàng vào DB cho một link đã chết — đúng dạng "chặn ở một đường, hở ở
        // đường kia" mà vòng review F02+F03 tìm ra 6/12 finding.
        //
        // ⚠️ Gọi CHÍNH helper mà cổng gọi, không viết lại phép kiểm tương đương — xem javadoc
        // requireLiveScope về việc bản đầu của method này đã tự tạo ra đúng cái lỗ đó.
        requireLiveScope(link);

        // ⚠️ MỘT mã lỗi cho CẢ HAI nhánh — link không đặt mật khẩu, và mật khẩu sai. Xem javadoc
        // interface: trả lời trung thực ở nhánh đầu biến endpoint thành máy dò "link nào được bảo vệ".
        if (link.getPassphraseHash() == null
                || !passwordEncoder.matches(passphrase, link.getPassphraseHash())) {
            AUDIT_LOG.info("event=PORTAL_UNLOCK_FAILED shareLinkId={} ip={}", link.getId(), ipAddress);
            throw new AppException(ErrorCode.PORTAL_PASSPHRASE_INCORRECT);
        }

        String unlockToken = PortalTokenHasher.generateUnlockToken();
        // KHÔNG set .id() thủ công: @GeneratedValue(UUID) cần id=null lúc save() để Hibernate đi đường
        // persist() (INSERT). Set sẵn id khiến save() đi merge(), UPDATE 0 dòng, ném
        // StaleObjectStateException — bài học F01, lặp lại ở F08 B3.
        unlockRepository.save(ClientShareLinkUnlock.builder()
                .clientShareLinkId(link.getId())
                .tokenHash(PortalTokenHasher.hash(unlockToken))
                .expiresAt(now.plusHours(portalProperties.getUnlockTtlHours()))
                .createdAt(now)
                .build());

        AUDIT_LOG.info("event=PORTAL_UNLOCK_SUCCEEDED shareLinkId={} clientId={} ip={}",
                link.getId(), link.getClientId(), ipAddress);
        return unlockToken;
    }

    /**
     * H7 — token mở khoá có mở được ĐÚNG link này không.
     *
     * <p><b>Tra theo CẶP (linkId, tokenHash), không theo tokenHash một mình.</b> Đây là F08 A7 và nó là
     * ranh giới bảo mật thật, không phải hình thức: một tra cứu toàn cục sẽ khiến token mở khoá của link
     * A thoả cổng của link B — tức mở được portal của khách hàng khác bằng mật khẩu của chính mình.
     * {@code PortalPassphraseIntegrationTest} ghim đúng ca đó.
     *
     * <p>Hạn lọc ở Java chứ không trong câu query, để {@link Clock} tiêm được quyết định "bây giờ" —
     * nếu không thì không test được cửa sổ hết hạn mà không {@code Thread.sleep}.
     */
    private boolean isUnlocked(String shareLinkId, String unlockToken, LocalDateTime now) {
        if (unlockToken == null || unlockToken.isBlank()) {
            return false;
        }
        return unlockRepository
                .findByClientShareLinkIdAndTokenHash(shareLinkId, PortalTokenHasher.hash(unlockToken))
                .filter(u -> u.getExpiresAt().isAfter(now))
                .isPresent();
    }

    /**
     * A11 — client gốc của link phải còn sống, và nếu nó đã bị gộp thì đi theo chuỗi tới client chính tắc.
     * Ném uniform 404 nếu không tìm được.
     *
     * <p><b>Tách ra làm helper dùng chung vì H7 suýt tạo ra đúng lỗi mà nó vá.</b> Bản đầu của
     * {@link #unlock} tự viết một phép kiểm A11 riêng bằng {@link #resolveCanonicalClientId} — trông
     * tương đương nhưng <b>yếu hơn thật sự</b>: {@code ClientRepository.findByIdAndProfileId} mà hàm đó
     * dùng KHÔNG lọc {@code status}/{@code deletedAt}, nên một client đã soft-delete vẫn xin được token
     * mở khoá, trong khi cổng thì chặn. Đó chính là "chặn ở một đường, hở ở đường kia" — dạng lỗi chiếm
     * 6/12 finding của vòng review F02+F03, tái diễn trong chính bản vá viết để chống nó. Một helper cho
     * cả hai đường là cách duy nhất khiến hai câu trả lời không thể lệch nhau.
     *
     * <p>{@code findPortalScope} đã lọc {@code status}/{@code deletedAt}/{@code mergedIntoId} cho TỪNG
     * hàng, nên client gốc đã chết làm tập trả về rỗng — nhưng kiểm tường minh ở đây thay vì dựa vào
     * hiệu ứng phụ của câu query, để lý do còn đọc được khi ai đó sửa query.
     */
    private LiveScope requireLiveScope(ClientShareLink link) {
        List<Client> scopeClients = clientRepository.findPortalScope(link.getClientId(), link.getProfileId());
        Optional<Client> root = scopeClients.stream()
                .filter(c -> c.getId().equals(link.getClientId()))
                .findFirst();
        Integer effectiveClientId = link.getClientId();
        if (root.isEmpty()) {
            // §0 gap #2 — findPortalScope tự loại mergedIntoId IS NOT NULL, nên một client gốc đã gộp vào
            // client khác luôn rơi vào nhánh rỗng này. Đi bộ theo chuỗi mergedIntoId tới client chính tắc
            // còn sống rồi tính lại phạm vi theo NÓ, đúng annotation #2 của state diagram, thay vì 404 ngay.
            Integer canonicalId = resolveCanonicalClientId(link.getClientId(), link.getProfileId());
            if (canonicalId != null) {
                scopeClients = clientRepository.findPortalScope(canonicalId, link.getProfileId());
                root = scopeClients.stream().filter(c -> c.getId().equals(canonicalId)).findFirst();
                effectiveClientId = canonicalId;
            }
            if (root.isEmpty()) {
                // Client gốc không ACTIVE / đã soft-delete / chuỗi gộp đứt hoặc lặp / thuộc profile khác.
                log.debug("portal.gate.client_not_live shareLinkId={} clientId={}", link.getId(), link.getClientId());
                throw unavailable();
            }
        }
        return new LiveScope(effectiveClientId, scopeClients);
    }

    /** Kết quả của {@link #requireLiveScope}: id client chính tắc còn sống + toàn bộ phạm vi của nó. */
    private record LiveScope(Integer effectiveClientId, List<Client> scopeClients) {
    }

    /**
     * §0 gap #2 — đi bộ chuỗi {@code mergedIntoId} tới client chính tắc (KHÔNG còn bị gộp tiếp) trong CÙNG
     * {@code profileId}. Trả {@code null} nếu chuỗi đứt (một mắt xích đã bị xoá hẳn hoặc đổi profile) hoặc
     * có vòng lặp (dữ liệu hỏng) — cả hai coi như "không tìm được client chính tắc", để caller trả về đúng
     * uniform 404 thay vì {@code NullPointerException} hoặc treo vô hạn.
     */
    private Integer resolveCanonicalClientId(Integer startClientId, String profileId) {
        Set<Integer> visited = new HashSet<>();
        Integer current = startClientId;
        for (int hop = 0; hop < MAX_MERGE_CHAIN_HOPS; hop++) {
            if (!visited.add(current)) {
                return null;
            }
            Client c = clientRepository.findByIdAndProfileId(current, profileId).orElse(null);
            if (c == null) {
                return null;
            }
            if (c.getMergedIntoId() == null) {
                return current;
            }
            current = c.getMergedIntoId();
        }
        return null;
    }

    /** VX-R08 — whether the client this link opens onto (or the brand it belongs to) demands a password. */
    private static boolean requiresLinkPassword(List<Client> scopeClients, Integer effectiveClientId) {
        return scopeClients.stream()
                .filter(c -> effectiveClientId == null || effectiveClientId.equals(c.getId())
                        || effectiveClientId.equals(c.getParentId()))
                .anyMatch(c -> Boolean.TRUE.equals(c.getRequireLinkPassword()));
    }

    private static AppException unavailable() {
        return new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE);
    }
}
