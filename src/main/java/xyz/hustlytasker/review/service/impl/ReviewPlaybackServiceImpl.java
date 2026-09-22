package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.response.PlaybackTicketResponse;
import xyz.hustlytasker.review.dto.response.SignedUrlResponse;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.MuxPlaybackTokenIssuer;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.GuestShareGateService;
import xyz.hustlytasker.review.service.ReviewPlaybackService;
import xyz.hustlytasker.review.util.GuestShareVersionResolver;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.storage.ReviewMediaTypes;

@Service
@RequiredArgsConstructor
public class ReviewPlaybackServiceImpl implements ReviewPlaybackService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final ReviewVersionRepository versionRepository;
    private final ReviewAccessGuard accessGuard;
    private final MuxPlaybackTokenIssuer tokenIssuer;
    private final GuestShareGateService guestShareGateService;
    private final GuestShareVersionResolver guestShareVersionResolver;
    private final R2Storage r2Storage;
    private final java.time.Clock clock;
    private final ReviewImagePreviewGenerator previewGenerator;

    /** RV E3/E4 — cùng TTL với {@code /raw} của ảnh đính kèm: đủ cho một lượt mở/tải, ngắn để link lộ ra không sống lâu. */
    private static final java.time.Duration SIGNED_URL_TTL = java.time.Duration.ofMinutes(15);

    @Override
    @Transactional(readOnly = true)
    public PlaybackTicketResponse issueTicket(String userId, String versionId) {
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(versionId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        // "version không tồn tại" và "version của workspace khác" trả cùng một lỗi — nếu khác nhau,
        // endpoint này thành máy dò versionId có thật.
        accessGuard.requireVersionAccess(userId, version.getWorkspaceId());

        if (version.getPipelineStatus() != ReviewPipelineStatus.READY || version.getMuxPlaybackId() == null) {
            // Chưa có gì để xem. 409 chứ không 404: tài nguyên tồn tại, chỉ là chưa tới lúc.
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }

        // Vé video và vé thumbnail là HAI vé khác nhau (aud=v và aud=t) — Mux không cho dùng vé này
        // mở thứ kia. Phát cả hai cùng lúc để client không phải gọi thêm một vòng nữa chỉ để lấy ảnh.
        AUDIT_LOG.info("event=REVIEW_PLAYBACK_TICKET userId={} workspaceId={} versionId={}",
                userId, version.getWorkspaceId(), versionId);

        return buildTicket(version);
    }

    /**
     * F08 E1/E2 (**A13**, giải bằng cách đọc code chứ không đoán — xem javadoc interface và ghi chú
     * về {@code allowDownload} bên dưới).
     *
     * <p><b>E2 — "bản mới nhất hay bản nào cũng được?" KHÔNG phải một quyết định mới.</b> Nó đã được
     * trả lời một lần ở {@link GuestShareVersionResolver} và câu trả lời là {@code showAllVersions}
     * của chính link: mặc định {@code false} ⇒ chỉ bản HEAD; bật lên ⇒ mọi bản trong board. Dùng
     * lại đúng resolver đó ở đây là điều kiện để luật không lệch giữa ba đường của khách (comment,
     * quyết định, xem) — thay vì viết lần thứ ba một biến thể hơi khác.
     *
     * <p><b>E3 — {@code allowDownload}/{@code downloadOnlyWhenApproved} KHÔNG gate được cái vé này,
     * và đó là một sự thật kỹ thuật, không phải một lựa chọn.</b> Câu hỏi A13 giả định "tải xuống"
     * là một {@code Audience} khác của vé Mux. Không phải: {@code MuxPlaybackTokenIssuer.Audience}
     * chỉ có {@code VIDEO}/{@code THUMBNAIL}/{@code STORYBOARD} (claim {@code v}/{@code t}/{@code s})
     * — đó là ba thứ để XEM. Tải bản gốc trên Mux là cơ chế khác hẳn (static rendition / MP4Support),
     * và trong dự án này còn có đường thứ hai là presigned GET thẳng từ R2. Cả hai đều là một
     * ENDPOINT RIÊNG chưa tồn tại. Nên: hai cờ đó chưa có gì để gate ở đây; chúng sẽ là guard của
     * endpoint tải xuống khi nào endpoint ấy được viết. Ghi ra để lần sau không ai đi tìm chỗ "quên
     * kiểm allowDownload" trong hàm này.
     */
    @Override
    @Transactional(readOnly = true)
    public PlaybackTicketResponse issueGuestTicket(String slug, String unlockToken, String versionId) {
        // requireShare (không phải resolveGate): xin vé là một THAO TÁC có kết quả đúng/sai, không
        // phải một màn hình để render. Link chết/hết hạn/chưa mở khoá phải trả lỗi thật.
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        GuestShareVersionResolver.ResolvedVersion resolved = guestShareVersionResolver.resolve(share, versionId);
        ReviewVersion version = resolved.version();

        // E4: DÙNG LẠI 1152, không đẻ mã mới. Ngữ nghĩa y hệt đường nhân viên ("có thật, chưa tới
        // lúc"), và một mã thứ hai cho cùng một tình huống chỉ làm client phải xử lý hai nhánh.
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY || version.getMuxPlaybackId() == null) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }

        AUDIT_LOG.info("event=REVIEW_GUEST_PLAYBACK_TICKET shareLinkId={} workspaceId={} versionId={} head={}",
                share.getId(), version.getWorkspaceId(), versionId, resolved.isHead());

        return buildTicket(version);
    }

    // ================================================================================ RV E3/E4

    @Override
    @Transactional(readOnly = true)
    public SignedUrlResponse issueViewUrl(String userId, String versionId) {
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(versionId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireVersionAccess(userId, version.getWorkspaceId());
        SignedUrlResponse response = signedImageUrl(version);
        AUDIT_LOG.info("event=REVIEW_VIEW_URL userId={} workspaceId={} versionId={}", userId, version.getWorkspaceId(), versionId);
        return response;
    }

    /**
     * AF C3 (OPEN_ITEMS N45 (2), chốt 2026-09-12). Trước bản vá hàm này không đọc cờ tải nào: link TẮT tải vẫn đưa khách presign
     * bản GỐC, nên "chặn tải" với ảnh chỉ là UI. Nay: khách tải được đúng bản này (D-AF-10, cùng điều kiện
     * {@link #issueGuestDownloadUrl}) ⇒ bản gốc như cũ; ngược lại ⇒ bản preview ~1600px webp. Chưa có preview ⇒ 1341 (và nộp
     * việc sinh — lười ở lượt xem đầu như hệ cũ, nhưng không chặn request); không sinh được ⇒ 1342. <b>Không nhánh nào rơi về
     * bản gốc.</b> Nhân viên ({@link #issueViewUrl}) giữ bản gốc.
     */
    @Override
    @Transactional(readOnly = true)
    public SignedUrlResponse issueGuestViewUrl(String slug, String unlockToken, String versionId) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        ReviewVersion version = guestShareVersionResolver.resolve(share, versionId).version();
        boolean original = guestMayDownload(share, version);
        SignedUrlResponse response = original ? signedImageUrl(version) : signedPreviewUrl(version);
        AUDIT_LOG.info("event=REVIEW_GUEST_VIEW_URL shareLinkId={} workspaceId={} versionId={} original={}",
                share.getId(), version.getWorkspaceId(), versionId, original);
        return response;
    }

    /** D-AF-10 — đúng cặp cờ {@link #issueGuestDownloadUrl} kiểm: xem bản gốc là tải bản gốc. */
    private static boolean guestMayDownload(ShareLink share, ReviewVersion version) {
        return share.isAllowDownload()
                && (!share.isDownloadOnlyWhenApproved() || version.getReviewState() == ReviewState.APPROVED);
    }

    private SignedUrlResponse signedPreviewUrl(ReviewVersion version) {
        if (version.getMediaKind() != ReviewMediaKind.IMAGE) {
            throw new AppException(ErrorCode.REVIEW_VIEW_URL_NOT_IMAGE);
        }
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY || version.getR2Key() == null) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }
        if (version.getPreviewKey() != null) {
            return SignedUrlResponse.builder()
                    .versionId(version.getId())
                    .fileName(version.getFileName())
                    .mimeType(ReviewImagePreviewGenerator.PREVIEW_CONTENT_TYPE)
                    .url(r2Storage.presignViewObject(version.getPreviewKey(), SIGNED_URL_TTL,
                            ReviewImagePreviewGenerator.PREVIEW_CONTENT_TYPE))
                    .expiresAt(java.time.LocalDateTime.now(clock).plus(SIGNED_URL_TTL))
                    .build();
        }
        if (version.getPreviewFailedAt() != null) {
            throw new AppException(ErrorCode.REVIEW_PREVIEW_UNAVAILABLE);
        }
        // Nộp thẳng, không afterCommit: exception bên dưới rollback transaction chỉ-đọc này nên afterCommit sẽ không bao giờ chạy,
        // còn hàng version đã commit từ trước — không có gì chưa commit để thread preview đọc nhầm.
        previewGenerator.submit(version.getId());
        throw new AppException(ErrorCode.REVIEW_PREVIEW_PENDING);
    }

    @Override
    @Transactional(readOnly = true)
    public SignedUrlResponse issueGuestDownloadUrl(String slug, String unlockToken, String versionId) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        // Cờ link kiểm TRƯỚC resolver: "link này không cho tải" không phụ thuộc bản nào, và trả lời nó trước không lộ gì.
        if (!share.isAllowDownload()) {
            throw new AppException(ErrorCode.GUEST_DOWNLOAD_DISABLED);
        }
        ReviewVersion version = guestShareVersionResolver.resolve(share, versionId).version();
        if (share.isDownloadOnlyWhenApproved() && version.getReviewState() != ReviewState.APPROVED) {
            throw new AppException(ErrorCode.GUEST_DOWNLOAD_NOT_APPROVED);
        }
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY || version.getR2Key() == null) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }
        AUDIT_LOG.info("event=REVIEW_GUEST_DOWNLOAD_URL shareLinkId={} workspaceId={} versionId={}",
                share.getId(), version.getWorkspaceId(), versionId);
        return signedUrl(version);
    }

    /** Q-RV-11: ảnh gốc, không qua VPS. Video không có view-url — vé Mux là đường xem duy nhất của nó. */
    private SignedUrlResponse signedImageUrl(ReviewVersion version) {
        // VX-E07: a PDF's original too — the team's review page renders it (served opaque, see ReviewMediaTypes).
        if (version.getMediaKind() != ReviewMediaKind.IMAGE && version.getMediaKind() != ReviewMediaKind.PDF) {
            throw new AppException(ErrorCode.REVIEW_VIEW_URL_NOT_IMAGE);
        }
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY || version.getR2Key() == null) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }
        return signedUrl(version);
    }

    /** AF C1 (3): mọi presign ở đây là inline (không disposition) ⇒ ép kiểu phục vụ, xem {@link ReviewMediaTypes}. */
    private SignedUrlResponse signedUrl(ReviewVersion version) {
        return SignedUrlResponse.builder()
                .versionId(version.getId())
                .fileName(version.getFileName())
                .mimeType(version.getMimeType())
                .url(r2Storage.presignViewObject(version.getR2Key(), SIGNED_URL_TTL,
                        ReviewMediaTypes.servedContentType(version.getMimeType())))
                .expiresAt(java.time.LocalDateTime.now(clock).plus(SIGNED_URL_TTL))
                .build();
    }

    /** Vé video và vé thumbnail là HAI vé khác nhau — xem comment ở {@link #issueTicket}. */
    private PlaybackTicketResponse buildTicket(ReviewVersion version) {
        return PlaybackTicketResponse.builder()
                .versionId(version.getId())
                .playbackId(version.getMuxPlaybackId())
                .token(tokenIssuer.issue(version.getMuxPlaybackId(), MuxPlaybackTokenIssuer.Audience.VIDEO))
                .thumbnailToken(tokenIssuer.issue(version.getMuxPlaybackId(), MuxPlaybackTokenIssuer.Audience.THUMBNAIL))
                .expiresAt(tokenIssuer.expiresAt())
                .build();
    }
}
