package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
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
    private final ClientRepository clientRepository;
    private final WorkspaceRepository workspaceRepository;
    private final RateLimitService rateLimitService;
    private final Clock clock;

    @Override
    public ShareLinkScope resolveShareToken(String rawToken, boolean recordAccess, String ipAddress) {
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
        // Client gốc phải còn sống. `findPortalScope` đã lọc status/deletedAt/mergedIntoId cho TỪNG hàng,
        // nên một client gốc đã chết sẽ làm tập trả về rỗng — nhưng kiểm tường minh ở đây thay vì dựa vào
        // hiệu ứng phụ của câu query, để lý do còn đọc được khi ai đó sửa query.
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

        // msg#47 (§0 gap #1) — lớp giới hạn THỨ HAI theo tokenHash, đặt SAU khi token đã qua mọi kiểm định
        // tính hợp lệ (đúng vị trí "valid branch" của cụm 4, khác msg#44's per-IP đặt sớm ở đầu method).
        // Thất bại rơi vào CÙNG uniform 404 như per-IP — rate-limit không được phân biệt được với "token
        // không tồn tại" (nguyên tắc javadoc RateLimitService.isPortalShareTokenAllowed).
        if (!rateLimitService.isPortalShareTokenAllowed(link.getTokenHash())) {
            log.debug("portal.gate.token_rate_limited shareLinkId={}", link.getId());
            throw unavailable();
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

    private static AppException unavailable() {
        return new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE);
    }
}
