package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.service.AgencyBrand;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.dto.response.ShareContentResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.entity.ShareLinkUnlock;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.repository.ShareLinkUnlockRepository;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.review.service.GuestShareGateService;
import xyz.hustlytasker.review.util.ClientDownloadRule;
import xyz.hustlytasker.review.util.GuestTokenGenerator;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import xyz.hustlytasker.review.entity.ReviewState;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.service.WorkspaceSettingsService;

/**
 * F08 B2/B3/B5. Đối chiếu sequence cụm 1 (#1-16) + msg#34-35 (requireShare trong cụm quyết định).
 */
@Service
@RequiredArgsConstructor
public class GuestShareGateServiceImpl implements GuestShareGateService {

    private final ShareLinkRepository shareLinkRepository;
    private final WorkspaceRepository workspaceRepository;
    private final ShareLinkUnlockRepository shareLinkUnlockRepository;
    private final ShareLinkItemRepository shareLinkItemRepository;
    private final ReviewVersionRepository versionRepository;
    private final TaskRepository taskRepository;
    private final ClientRepository clientRepository;
    private final WorkspaceSettingsService workspaceSettingsService;
    private final RateLimitService rateLimitService;
    private final PasswordEncoder passwordEncoder;
    private final ReviewProperties reviewProperties;
    private final Clock clock;
    private final AgencyBrandService agencyBrandService;
    private final ClientFeedbackReopenService clientFeedbackReopenService;
    private final ClientDownloadRule clientDownloadRule;

    /**
     * <b>KHÔNG có {@code @Transactional} — cố ý</b> (F08-2, vòng review 5). Đây là đường phục vụ một
     * {@code GET} ẩn danh; bọc cả method trong một transaction GHI khiến mỗi lượt tải trang của người
     * lạ mở một write transaction, kể cả 3 nhánh không ghi gì (UNAVAILABLE/EXPIRED/PASSWORD_REQUIRED).
     * Phần duy nhất cần transaction là câu đếm view, và nó tự mang theo
     * ({@link ShareLinkRepository#recordView}) đúng khuôn {@code TaskRepository.casUpdateStatus} của
     * F04 — nơi transaction thuộc về query, không thuộc về vòng gọi nó.
     */
    @Override
    public GateResult resolveGate(String slug, String unlockToken) {
        // #3: not_found và revoked PHẢI render CÙNG một GateResult — xem ErrorCode.SHARE_UNAVAILABLE.
        ShareLink share = shareLinkRepository.findBySlug(slug)
                .filter(s -> s.getRevokedAt() == null)
                .filter(this::workspaceIsLive)
                .orElse(null);
        if (share == null) {
            return new GateResult(GateStatus.UNAVAILABLE, null);
        }
        if (share.getExpiresAt() != null && share.getExpiresAt().isBefore(LocalDateTime.now(clock))) {
            return new GateResult(GateStatus.EXPIRED, share);
        }
        if (share.getPasswordHash() == null && brandRequiresPassword(share)) {
            // VX-R08 — the brand demands a password and this link has none: not a working link (asking for a
            // password nobody set would leave the client nowhere).
            return new GateResult(GateStatus.UNAVAILABLE, null);
        }
        if (share.getPasswordHash() != null && !isUnlocked(share.getId(), unlockToken)) {
            return new GateResult(GateStatus.PASSWORD_REQUIRED, share);
        }

        // #16 buildGuestShareContent bump viewCount/lastViewedAt — B2 xem là một phần của "vào được
        // cổng", không đợi tới B6 mới đếm, vì gate OK là thời điểm khách thực sự thấy nội dung.
        // Bulk update chứ không setter+save: xem javadoc recordView (F08-2 updatedAt, F08-3 lost update).
        shareLinkRepository.recordView(share.getId(), LocalDateTime.now(clock));

        return new GateResult(GateStatus.OK, share);
    }

    @Override
    public ShareLink requireShare(String slug, String unlockToken) {
        ShareLink share = shareLinkRepository.findBySlug(slug)
                .filter(s -> s.getRevokedAt() == null)
                .filter(this::workspaceIsLive)
                .orElseThrow(() -> new AppException(ErrorCode.SHARE_UNAVAILABLE));
        if (share.getExpiresAt() != null && share.getExpiresAt().isBefore(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.SHARE_EXPIRED);
        }
        if (share.getPasswordHash() == null && brandRequiresPassword(share)) {
            throw new AppException(ErrorCode.SHARE_UNAVAILABLE);
        }
        if (share.getPasswordHash() != null && !isUnlocked(share.getId(), unlockToken)) {
            throw new AppException(ErrorCode.SHARE_PASSWORD_REQUIRED);
        }
        return share;
    }

    @Override
    @Transactional
    public String unlock(String slug, String rawPassword, String ipAddress) {
        // Key theo slug (không phải shareLinkId — chưa tra được share lúc rate-limit check), đúng
        // tài nguyên đang bị brute-force. checkRateLimit fail-closed sẵn (msg#11 failClosed).
        if (!rateLimitService.isShareUnlockAllowed(slug, ipAddress)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        ShareLink share = shareLinkRepository.findBySlug(slug)
                .filter(s -> s.getRevokedAt() == null)
                .filter(this::workspaceIsLive)
                .orElseThrow(() -> new AppException(ErrorCode.SHARE_UNAVAILABLE));
        if (share.getExpiresAt() != null && share.getExpiresAt().isBefore(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.SHARE_EXPIRED);
        }
        if (share.getPasswordHash() == null || !passwordEncoder.matches(rawPassword, share.getPasswordHash())) {
            throw new AppException(ErrorCode.SHARE_PASSWORD_INCORRECT);
        }

        String rawToken = GuestTokenGenerator.generate();
        LocalDateTime now = LocalDateTime.now(clock);
        // KHÔNG set .id() thủ công: @GeneratedValue(GenerationType.UUID) cần id=null lúc save() để
        // Hibernate đi đường persist() (INSERT). Set sẵn id khiến save() đi đường merge() (coi như
        // hàng đã tồn tại), UPDATE 0 dòng, và ném StaleObjectStateException — bắt được bằng cách gọi
        // endpoint thật, không phải đọc code (F01's bài học lặp lại). Đúng khuôn mọi entity khác
        // trong review module (ReviewComment/ShareLink/UploadSession — không chỗ nào set .id()).
        shareLinkUnlockRepository.save(ShareLinkUnlock.builder()
                .shareLinkId(share.getId())
                .tokenHash(GuestTokenGenerator.hash(rawToken))
                .expiresAt(now.plusHours(reviewProperties.getShare().getUnlockTtlHours()))
                .createdAt(now)
                .build());
        return rawToken;
    }

    /**
     * F08 B6. {@code readOnly = true} — cố ý KHÔNG mở transaction ghi cho một trang khách chỉ đọc,
     * cùng lý do F08-2 đã gỡ {@code @Transactional} khỏi {@code resolveGate}. Lượt xem đã được đếm
     * ở {@code /gate}; endpoint này không đếm lần thứ hai, nếu không mỗi lần mở trang cộng 2.
     */
    /**
     * VX-R08 — does the brand behind this link require a password? Read through the link's task, which is the only
     * thing that names a brand: a link the team made by hand on the Files page has no task and no brand to ask.
     */
    private boolean brandRequiresPassword(ShareLink share) {
        if (share.getTaskId() == null) {
            return false;
        }
        Integer clientId = taskRepository.findById(share.getTaskId()).map(Task::getClientId).orElse(null);
        return clientId != null && clientRepository.findById(clientId)
                .map(c -> Boolean.TRUE.equals(c.getRequireLinkPassword()))
                .orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public ShareContentResponse getContent(String slug, String unlockToken) {
        ShareLink share = requireShare(slug, unlockToken);

        List<ReviewAsset> assets = shareLinkItemRepository.findAssetsForShare(share.getId(), share.getWorkspaceId());

        // Scoped to the link's workspace: an asset only ever points at a task of its own workspace, but the header must
        // never be the place that proves otherwise.
        Map<String, Task> tasks = taskRepository.findAllById(assets.stream()
                        .map(ReviewAsset::getTaskId).filter(Objects::nonNull).distinct().toList()).stream()
                .filter(t -> share.getWorkspaceId().equals(t.getWorkspaceId()))
                .collect(Collectors.toMap(Task::getId, Function.identity()));
        Map<Integer, String> projectNames = clientRepository.findAllById(tasks.values().stream()
                        .map(Task::getClientId).filter(Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(Client::getId, Client::getName));

        // Spec v2 §7.2 T2 step 4: when the task's waiting notes reach the team — the job's own window, read once. Only on
        // the task's own client link: a staff-made link of the same cut (a director, a subcontractor) is not the client, and
        // must not be told their notes reopen the task (step 6).
        Map<String, Instant> reopensAt = SharesServiceImpl.isTaskClientLink(share)
                ? clientFeedbackReopenService.reopensAt(List.of(share.getTaskId()))
                : Map.of();

        List<ShareContentResponse.Asset> payload = assets.stream()
                .map(asset -> {
                    Task task = asset.getTaskId() == null ? null : tasks.get(asset.getTaskId());
                    ShareContentResponse.Asset item = ShareContentResponse.Asset.fromEntity(asset,
                            visibleVersions(share, asset),
                            task == null ? null : task.getTitle(),
                            task == null || task.getClientId() == null ? null : projectNames.get(task.getClientId()));
                    item.setReopensAt(task == null ? null : reopensAt.get(task.getId()));
                    return item;
                })
                .toList();

        AgencyBrand agency = agencyBrandService.forWorkspace(share.getWorkspaceId());
        String downloadRule = downloadRule(share, tasks);
        return ShareContentResponse.builder()
                .allowComments(share.isAllowComments())
                .allowDownload(!"OFF".equals(downloadRule))
                .downloadRule(downloadRule)
                .showAllVersions(share.isShowAllVersions())
                .assets(payload)
                .reopensAt(payload.stream().map(ShareContentResponse.Asset::getReopensAt).filter(Objects::nonNull)
                        .min(Comparator.naturalOrder()).orElse(null))
                .brand(new ShareContentResponse.Brand(agency.agencyName(), agency.logoUrl(), agency.accent(),
                        agency.showAgencyBranding(), agency.whiteLabel()))
                .build();
    }

    /**
     * VX-R02 — what the board may say about downloads. A task's client link follows the agency's policy (and, under
     * MANUAL, whether this task was opened); a staff-made link keeps its own flags. Per-version approval is left to the
     * page: it already knows each version's decision.
     */
    private String downloadRule(ShareLink share, Map<String, Task> tasks) {
        if (share.getTaskId() == null) {
            if (!share.isAllowDownload()) {
                return "OFF";
            }
            return share.isDownloadOnlyWhenApproved() ? "AFTER_APPROVAL" : "ALWAYS";
        }
        Task task = tasks.get(share.getTaskId());
        return switch (workspaceSettingsService.clientDownloadPolicy(share.getWorkspaceId())) {
            case ALWAYS -> "ALWAYS";
            case AFTER_APPROVAL -> "AFTER_APPROVAL";
            case MANUAL -> task != null && task.isClientDownloadGranted() ? "GRANTED" : "OFF";
        };
    }

    /**
     * {@code showAllVersions} quyết định khách thấy mấy bản — CÙNG một luật mà
     * {@code GuestShareVersionResolver} dùng để chặn ghi/xem trên bản cũ. Hai chỗ phải nói cùng một
     * câu: nếu ở đây bày ra một bản mà resolver sẽ trả 404 khi khách bấm vào, thì board có nút chết.
     *
     * <p>Bản {@code DRAFT} bị lọc ở cả hai chế độ: nó là bản chưa xử lý xong / chưa sẵn sàng để ai
     * nhìn, và quyết định trên nó đã bị chặn bằng 409 ở C3.
     */
    private List<ShareContentResponse.Version> visibleVersions(ShareLink share, ReviewAsset asset) {
        if (!share.isShowAllVersions()) {
            if (asset.getCurrentVersionId() == null) {
                return List.of();
            }
            return versionRepository.findByIdAndDeletedAtIsNull(asset.getCurrentVersionId())
                    .filter(v -> v.getReviewState() != ReviewState.DRAFT)
                    .map(v -> List.of(guestVersion(share, v)))
                    .orElseGet(List::of);
        }
        return versionRepository
                .findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(
                        share.getWorkspaceId(), asset.getId())
                .stream()
                .filter(v -> v.getReviewState() != ReviewState.DRAFT)
                .map(v -> guestVersion(share, v))
                .toList();
    }

    private ShareContentResponse.Version guestVersion(ShareLink share, ReviewVersion version) {
        ShareContentResponse.Version item = ShareContentResponse.Version.fromEntity(version);
        item.setCanDownload(clientDownloadRule.forGuestVersion(share, version) == ClientDownloadRule.Outcome.ALLOWED);
        return item;
    }

    // F08 A7 — namespaced lookup, cả unlock lẫn guest session (GuestSessionServiceImpl) đi cùng khuôn.
    /**
     * <b>Workspace vào thùng rác ⇒ link {@code /r/} của khách chết ngay</b> — quyết định của user,
     * 2026-08-26, câu hỏi mở duy nhất mà bảng rule × path của F08 F6 để lại (HISTORY_WORK_LOG §15.2).
     *
     * <p>Hai cách đọc đều có lý và user chọn vế nghiêm hơn: xoá workspace là một ý định rõ ràng, và
     * để lại một cánh cửa mà người ngoài vẫn bình luận / duyệt / nhận thư qua đó thì cái "xoá" kia
     * không có nghĩa gì. Vế bị bỏ (giữ link sống tới lúc hard-delete, vì soft-delete có cửa sổ khôi
     * phục) được ghi lại ở đây để lần sau không ai tưởng là chưa cân nhắc.
     *
     * <p><b>Trả về UNAVAILABLE, không phải một mã riêng</b> — cùng luật msg#5 đã gộp not_found với
     * revoked: khách là người NGOÀI tổ chức, và "workspace của công ty này vừa bị xoá" là trạng thái
     * nội bộ. Một mã lỗi riêng biến endpoint thành máy dò tình trạng workspace cho bất kỳ ai còn giữ
     * một slug cũ.
     *
     * <p><b>Đặt ở ĐÂY, không rải ra từng đường:</b> cả ba lối vào của khách ({@code resolveGate},
     * {@code requireShare}, {@code unlock}) đều nạp {@code ShareLink} qua đúng ba câu lệnh này, nên
     * một bộ lọc ở đây là một bộ lọc cho mọi endpoint khách — hiện tại và cả những endpoint chưa
     * viết. Đó chính là bài học của bảng rule × path: một luật cài ở một chỗ không quên được, một
     * luật rải ở tám chỗ thì lần thứ chín sẽ quên.
     *
     * <p><b>Ngoại lệ có chủ đích: huỷ đăng ký (D3) KHÔNG đi qua đây</b> và vẫn chạy bình thường trên
     * workspace đã xoá. Không bao giờ được chặn đường một người ngoài dừng nhận thư — thứ duy nhất
     * còn lại cho họ khi đó là nút "spam".
     */
    private boolean workspaceIsLive(ShareLink share) {
        return workspaceRepository.findById(share.getWorkspaceId())
                .map(w -> w.getStatus() == WorkspaceStatus.ACTIVE)
                .orElse(false);
    }

    private boolean isUnlocked(String shareLinkId, String unlockToken) {
        if (unlockToken == null || unlockToken.isBlank()) {
            return false;
        }
        return shareLinkUnlockRepository.findByShareLinkIdAndTokenHash(shareLinkId, GuestTokenGenerator.hash(unlockToken))
                .filter(u -> u.getExpiresAt().isAfter(LocalDateTime.now(clock)))
                .isPresent();
    }
}
