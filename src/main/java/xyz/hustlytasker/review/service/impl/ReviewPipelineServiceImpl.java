package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.webhook.entity.WebhookEvent;
import xyz.hustlytasker.review.event.MuxWebhookReceivedEvent;
import xyz.hustlytasker.review.media.MuxAssetInfo;
import xyz.hustlytasker.review.media.MuxAssetPayloadReader;
import xyz.hustlytasker.review.media.MuxEncodeProfile;
import xyz.hustlytasker.review.media.MuxInputCodecs;
import xyz.hustlytasker.review.media.MuxService;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.webhook.repository.WebhookEventRepository;
import xyz.hustlytasker.review.service.ReviewPipelineService;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.review.util.ClientLinkRevoker;
import xyz.hustlytasker.review.util.MagicByteSniffer;
import xyz.hustlytasker.review.util.ReviewAssetHeadPointer;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Giai đoạn E của F06.
 *
 * <p><b>Provider của F06 là Mux.</b> Checklist từng chốt A3 = Cloudflare Stream vì chi phí, nhưng
 * quyết định đó đã bị đảo lại (2026-08-24, user chốt theo luồng 6 bước): Mux. Hệ quả tốt là schema
 * khớp sẵn — {@code ReviewVersion.muxAssetId}/{@code muxPlaybackId} giữ đúng tên, không cần migration.
 * Hệ quả cần nhớ là chi phí: Mux tính encode/phút + lưu trữ + phát, và A5 chốt không giới hạn dung
 * lượng upload.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewPipelineServiceImpl implements ReviewPipelineService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** F16 D8 — chuyển sang hằng dùng chung: sweep (d) của janitor lọc theo đúng giá trị này. */
    private static final String PROVIDER = WebhookEvent.PROVIDER_MUX;
    private static final String EVENT_ASSET_READY = "video.asset.ready";
    private static final String EVENT_ASSET_ERRORED = "video.asset.errored";

    private final ReviewProperties properties;
    private final WebhookEventRepository webhookEventRepository;
    private final ReviewVersionRepository versionRepository;
    private final ReviewAssetRepository assetRepository;
    // Spec v2 §15: the uploader's "vN ready" is written after READY commits — a notice that cannot be saved never undoes
    // READY any more (the pre-v2 rule here was the opposite).
    private final ReviewStaffNotifier staffNotifier;
    // §9.1 step 3: a READY on a binned cut still leaves its one history row (VERSION_TRASHED), through the review → task door.
    private final TaskSyncService taskSyncService;
    private final R2Storage r2Storage;
    private final MuxService muxService;
    /** BG3: gói hiệu lực của profile sở hữu workspace quyết định nút chi phí Mux (D-BG-1). */
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;
    private final ApplicationEventPublisher eventPublisher;
    // Bean auto-config của Spring Boot 4.1 là Jackson 3 (tools.jackson.databind.ObjectMapper), KHÔNG
    // phải com.fasterxml Jackson 2 — cả hai jar cùng nằm trên classpath (jjwt-jackson kéo bản 2 vào),
    // và inject nhầm thì compile vẫn xanh rồi context chết lúc khởi động. Xem RestAuthenticationEntryPoint.
    private final ObjectMapper objectMapper;
    private final Clock clock;
    /** OC C4 — luật head chung của RV H. */
    private final ReviewAssetHeadPointer headPointer;
    // Spec v2 R5 / V7: the client links that would show a new head die in the head's own transaction (§9.1 step 4).
    private final ClientLinkRevoker clientLinkRevoker;

    // ================================================================================ E1

    @Override
    @Transactional
    public boolean recordWebhook(String rawBody) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (RuntimeException e) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        String eventId = text(root, "id");
        String type = text(root, "type");
        if (eventId == null || type == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }

        // #42: id do Mux cấp là khoá chính, nên lần retry thứ hai của cùng một sự kiện va PRIMARY KEY
        // và ON CONFLICT DO NOTHING nuốt nó. 0 dòng = đã thấy rồi, chỉ ack.
        int inserted = webhookEventRepository.insertIfAbsent(
                eventId, PROVIDER, type, rawBody, LocalDateTime.now(clock));
        if (inserted == 0) {
            log.debug("F06: webhook Mux {} đã có trong sổ, ack và bỏ qua", eventId);
            return false;
        }
        eventPublisher.publishEvent(new MuxWebhookReceivedEvent(eventId));
        return true;
    }

    // ================================================================================ E2

    @Override
    @Transactional
    public void dispatchToMux(String versionId) {
        ReviewVersion version = versionRepository.findById(versionId).orElse(null);
        if (version == null || version.getPipelineStatus() != ReviewPipelineStatus.PROCESSING) {
            // Sự kiện bền có thể chạy lại sau restart; lúc đó version đã đi tiếp hoặc đã bị dọn.
            // Đây là trạng thái bình thường, không phải lỗi.
            log.debug("F06: bỏ qua dispatchToMux cho versionId={} — không còn ở PROCESSING", versionId);
            return;
        }
        if (version.getMuxAssetId() != null) {
            log.debug("F06: versionId={} đã có muxAssetId, không tạo asset lần hai", versionId);
            return;
        }

        // #33: người gác cổng thật. mimeType do client khai không đáng tin — file .mp4 có thể là bất
        // cứ thứ gì. Đọc vài chục byte đầu bằng range-request (không tải cả file về VPS).
        byte[] head = r2Storage.readHead(version.getR2Key(), MagicByteSniffer.BYTES_NEEDED);
        if (!MagicByteSniffer.looksLike(head, version.getMediaKind())) {
            int failed = versionRepository.casFailed(versionId, "Nội dung file không phải video hợp lệ", LocalDateTime.now(clock));
            AUDIT_LOG.info("event=REVIEW_VERSION_REJECTED_MAGIC_BYTES versionId={} workspaceId={}",
                    versionId, version.getWorkspaceId());
            if (failed == 1) {
                // Spec v2 §11 / AC20: processing failed — the uploader must upload again, whatever stopped it.
                notifyUploaderFailed(version);
            }
            return;
        }

        // #35-36: đưa Mux một URL và để nó tự kéo. Byte không đi qua VPS ở bước này cũng vậy.
        Duration ttl = Duration.ofHours(properties.getR2().getIngestUrlTtlHours());
        String inputUrl = r2Storage.presignGetObject(version.getR2Key(), ttl);
        MuxEncodeProfile encodeProfile = encodeProfileFor(version);
        String muxAssetId;
        try {
            muxAssetId = muxService.createAssetFromUrl(inputUrl, versionId, encodeProfile);
        } catch (RuntimeException e) {
            // KHÔNG đánh FAILED ở đây: lỗi mạng/5xx tạm thời của Mux đáng được thử lại, và sự kiện
            // bền của Modulith sẽ tự thử lại. Đánh FAILED là chốt cửa vĩnh viễn (retry = version mới).
            log.error("F06: tạo Mux asset lỗi cho versionId={}, để event retry", versionId, e);
            throw e;
        }

        // #38: guard PROCESSING + null nằm trong câu UPDATE — nếu listener chạy lại sau khi lần trước
        // đã tạo asset, ta không được đè id mới lên id cũ (cột có UNIQUE index, và id cũ mới là cái
        // Mux nhắc tới trong webhook).
        if (versionRepository.attachMuxAsset(versionId, muxAssetId) == 0) {
            log.warn("F06: không gắn được muxAssetId={} vào versionId={} — trạng thái đã đổi", muxAssetId, versionId);
        }
    }

    /**
     * BG3 (D-BG-1): profile encode theo gói HIỆU LỰC (H24: gói giữ lại sau hạ gói) của profile sở hữu workspace — và
     * KHÔNG nhìn {@code enforced}: đây là cần gạt chi phí của ta, không phải khoá đối với khách. Không có workspace /
     * profile / gói ⇒ {@link MuxEncodeProfile#DEFAULT} = hành vi trước BG3 (BG-2), không đổi hoá đơn Mux của ai.
     */
    private MuxEncodeProfile encodeProfileFor(ReviewVersion version) {
        String profileId = workspaceRepository.findById(version.getWorkspaceId())
                .map(Workspace::getProfileId)
                .orElse(null);
        if (profileId == null) {
            return MuxEncodeProfile.DEFAULT;
        }
        MuxEncodeProfile profile = MuxEncodeProfile.forPlanQuality(
                entitlementsService.getEntitlements(profileId).videoQuality());
        log.debug("BG3: versionId={} workspaceId={} ⇒ Mux {}", version.getId(), version.getWorkspaceId(), profile);
        return profile;
    }

    // ================================================================================ E3

    @Override
    @Transactional
    public void applyWebhook(String webhookEventId) {
        WebhookEvent event = webhookEventRepository.findById(webhookEventId).orElse(null);
        if (event == null) {
            log.warn("F06: không tìm thấy WebhookEvent {} trong sổ", webhookEventId);
            return;
        }
        // #46: đã xử lý rồi thì thôi. Chốt thứ hai, độc lập với ON CONFLICT ở E1 — cái kia chặn GHI
        // trùng, cái này chặn XỬ LÝ trùng (vd sự kiện bền được thử lại sau khi đã áp dụng xong).
        if (event.getProcessedAt() != null) {
            return;
        }

        JsonNode root = objectMapper.readTree(event.getPayload());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = objectMapper.convertValue(root.path("data"), Map.class);
        MuxAssetInfo info = MuxAssetPayloadReader.read(data);

        if (info.assetId() == null) {
            log.warn("F06: webhook {} không có data.id, bỏ qua", webhookEventId);
            markProcessed(webhookEventId);
            return;
        }
        ReviewVersion version = versionRepository.findByMuxAssetId(info.assetId()).orElse(null);
        if (version == null) {
            // Có thể là asset tạo tay trên dashboard Mux, hoặc webhook về TRƯỚC khi ta kịp lưu
            // muxAssetId. Không đánh dấu processed để lần retry sau của Mux còn cơ hội khớp được.
            log.warn("F06: webhook {} trỏ tới muxAssetId={} chưa gắn với version nào", webhookEventId, info.assetId());
            return;
        }

        switch (event.getType()) {
            case EVENT_ASSET_READY -> applyReady(version, info);
            case EVENT_ASSET_ERRORED -> applyErrored(version, info.errorMessage());
            default -> log.debug("F06: bỏ qua webhook Mux loại {}", event.getType());
        }
        markProcessed(webhookEventId);
    }

    /** edge5 + #47: PROCESSING → READY, trỏ asset sang version này, và báo cho người đã up. */
    private void applyReady(ReviewVersion version, MuxAssetInfo info) {
        LocalDateTime now = LocalDateTime.now(clock);
        // Codec KHÔNG có trong webhook payload — asset object của Mux không mang trường nào như vậy
        // (xem MuxAssetInfo). Phải hỏi riêng endpoint input-info, và lời gọi đó cố ý không bao giờ
        // ném: nó chỉ điền hai cột metadata, không được phép chặn version sang READY.
        MuxInputCodecs codecs = muxService.getInputCodecs(version.getMuxAssetId());
        // OC C4 (N38): khoá hàng asset TRƯỚC casMuxReady — cùng thứ tự asset → version với thùng rác / RV H, và hai READY của
        // cùng asset chạy nối tiếp nên repoint ở dưới luôn thấy READY của lượt kia. Gọi Mux ở trên, ngoài khoá.
        String taskId = assetRepository.findAndLockById(version.getAssetId())
                .map(xyz.hustlytasker.review.entity.ReviewAsset::getTaskId).orElse(null);
        int updated = versionRepository.casMuxReady(
                version.getId(),
                ReviewState.AWAITING_REVIEW,
                info.playbackId(),
                now,
                info.durationMs(),
                info.width(),
                info.height(),
                info.fpsNumerator(),
                info.fpsDenominator(),
                codecs.videoCodec(),
                codecs.audioCodec());
        if (updated == 0) {
            // §9.1 step 1 / AC2: READY applies once per version — a second delivery changes and announces nothing.
            log.warn("F06: version {} không còn ở PROCESSING khi webhook ready tới", version.getId());
            return;
        }

        // Version hoặc asset đã vào thùng rác trong lúc Mux nén (D-RV-4, khuôn `ready_on_trashed_version` của hệ cũ): chỉ ghi
        // metadata (casMuxReady ở trên) để khôi phục ra bản xem được. KHÔNG trỏ head, KHÔNG xoá phê duyệt, KHÔNG phát sự kiện
        // Task — một bản đã bị bỏ đi không được lật task sang A2 hay thu hồi link đang sống của khách. RV-31: trước đây head
        // vẫn bị trỏ ở đây, nên lượt khôi phục asset thấy head "đã đúng" và bỏ qua bridge ⇒ khách mở link cũ thấy bản chưa ai
        // duyệt. Nay restoreItems trỏ head theo luật chung và bridge khi head tiến.
        //
        // Kiểm SAU casMuxReady bằng câu đọc mới: casMuxReady đang giữ khoá hàng version, lượt xoá asset UPDATE chính hàng đó
        // ⇒ nó hoặc đã commit trước (câu đọc thấy), hoặc phải chờ transaction này commit. Xoá lẻ version đang chạy là 1330 nên
        // không có ca version trong thùng rác mà asset còn sống; `version.getDeletedAt()` rẻ nên vẫn giữ.
        boolean trashed = version.getDeletedAt() != null
                || assetRepository.findByIdAndDeletedAtIsNull(version.getAssetId()).isEmpty();
        // OC C4 (N38): head theo luật chung của RV H (READY số lớn nhất), không "bản vừa READY". Trước đây setCurrentVersion vô
        // điều kiện ⇒ READY trễ của bản CŨ kéo head lùi, xoá phê duyệt và bridge lại. repoint tự clearApprovedStatus khi head
        // đổi (A6/FR-A04); head không đổi ⇒ không đụng gì.
        boolean headForward = !trashed && headPointer.repoint(version.getWorkspaceId(), version.getAssetId()).forward();

        // RV-1: nửa "Task" của note READY (F16 state) chạy ở listener bền, transaction riêng — lỗi phía Task
        // không được làm version mất READY. markProcessed chạy ngay sau đây là @Modifying(clearAutomatically) có
        // flushAutomatically (F17-1), nên bản ghi event_publication được flush trước khi context bị xoá.
        if (trashed) {
            // Spec v2 §9.1 step 3 / AC18: metadata only — no task change, no notice (not even the uploader's), no revoke.
            // Only the history row saying why (best effort, never fails READY).
            log.warn("RV-B: version {} READY khi nó hoặc asset của nó đang ở thùng rác — không đồng bộ Task, không báo ai",
                    version.getId());
            taskSyncService.recordReadyOnTrashedVersion(
                    version.getWorkspaceId(), version.getAssetId(), version.getId(), version.getUploaderId());
        } else if (!headForward) {
            // OC C4: bản cũ READY trễ — head vẫn là bản mới hơn, task/link khách không có gì mới để bridge.
            log.info("OC C4: version {} READY nhưng không phải head (đã có bản số lớn hơn READY) — không bridge", version.getId());
        } else {
            // Spec v2 §9.1 step 4 ("trước mọi việc khác") / R5: the links that would now serve this unapproved head die in
            // THIS transaction, with READY and the head — not later in the listener, which left /r/ serving the new head
            // until it ran (and for good if it failed). The listener still does V7's status part and the notices.
            int linksRevoked = clientLinkRevoker.revokeForNewHead(version.getWorkspaceId(), version.getAssetId());
            eventPublisher.publishEvent(new xyz.hustlytasker.review.event.ReviewVersionReadyEvent(
                    version.getWorkspaceId(), version.getAssetId(), version.getId(), version.getUploaderId(),
                    xyz.hustlytasker.review.event.ReviewVersionReadyEvent.Cause.PIPELINE_READY, linksRevoked));
        }
        if (!trashed) {
            notifyUploader(version, taskId);
        }
        AUDIT_LOG.info("event=REVIEW_VERSION_READY versionId={} workspaceId={} muxAssetId={}",
                version.getId(), version.getWorkspaceId(), version.getMuxAssetId());
    }

    /**
     * edge6: PROCESSING → FAILED. Retry nghĩa là up một version MỚI, không hồi sinh version này.
     *
     * <p>Nhận thẳng chuỗi lý do thay vì {@code JsonNode}: hai đường vào (webhook E3 và đối chiếu F3)
     * lấy lý do từ hai nguồn khác nhau nhưng phải áp dụng y hệt nhau.
     */
    private void applyErrored(ReviewVersion version, String reason) {
        String message = (reason == null || reason.isBlank()) ? "Mux xử lý video thất bại" : reason;
        int failed = versionRepository.casFailed(version.getId(), message, LocalDateTime.now(clock));
        AUDIT_LOG.info("event=REVIEW_VERSION_FAILED versionId={} workspaceId={} reason=mux_errored",
                version.getId(), version.getWorkspaceId());
        if (failed == 1) {
            // Spec v2 §11 / §15 / AC20: the task stays as it is; the uploader is told to upload again. Once per version:
            // casFailed is the gate, so a redelivered errored webhook or the janitor's reconcile tells nobody again.
            notifyUploaderFailed(version);
        }
    }

    /**
     * AC20 / §11 row 11-2 — "Version N failed to process — please upload it again", in-app, to the uploader, with the task
     * to open, after commit (§15: a notice that cannot be written never undoes FAILED). A cut binned meanwhile tells
     * nobody, like its READY (§9.1 step 3). Its own type since W5-A ({@code VIDEO_VERSION_FAILED}, V71).
     */
    private void notifyUploaderFailed(ReviewVersion version) {
        var asset = assetRepository.findByIdAndDeletedAtIsNull(version.getAssetId()).orElse(null);
        if (version.getDeletedAt() != null || asset == null) {
            return;
        }
        staffNotifier.send(List.of(ReviewStaffNotifier.Notice.builder()
                .userId(version.getUploaderId())
                .type(NotificationType.VIDEO_VERSION_FAILED)
                .title(StaffNoticeText.versionTitle(version.getVersionNumber()) + " failed to process — please upload it again")
                .body("The file " + StaffNoticeText.quoted(version.getFileName()) + " ("
                        + StaffNoticeText.version(version.getVersionNumber())
                        + ") could not be processed. Please upload the file again.")
                .taskId(asset.getTaskId())
                .actorId(null)
                // Locked row (AC20): listed in the agency matrix, never switched off.
                .matrixEvent(AgencyNotificationEvent.VERSION_FAILED)
                .profileId(profileIdOf(version.getWorkspaceId()))
                .build()));
    }

    /** The agency whose notification matrix applies (VX-E18); null when the workspace is gone (then it always sends). */
    private String profileIdOf(String workspaceId) {
        return workspaceId == null ? null
                : workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).orElse(null);
    }

    // ================================================================================ F3

    @Override
    @Transactional
    public void reconcileWithMux(String versionId) {
        ReviewVersion version = versionRepository.findById(versionId).orElse(null);
        if (version == null || version.getPipelineStatus() != ReviewPipelineStatus.PROCESSING) {
            // Webhook đã tới giữa lúc cron quét và lúc chạy tới đây. Bình thường, không phải lỗi.
            return;
        }
        if (version.getMuxAssetId() == null) {
            // Chưa từng giao được cho Mux: sự kiện bền của E2 mới là nơi lo việc đó, janitor không
            // được tự tạo asset (sẽ thành hai asset cho một version). Nhưng phải KÊU LÊN — trước đây
            // trạng thái này hoàn toàn vô hình.
            log.warn("F06 F3: versionId={} kẹt ở PROCESSING mà chưa có muxAssetId — dispatch chưa từng thành công",
                    versionId);
            return;
        }

        MuxAssetInfo info = muxService.getAsset(version.getMuxAssetId());
        if (info.isReady()) {
            log.warn("F06 F3: versionId={} đã ready trên Mux nhưng webhook không tới — áp dụng bằng đối chiếu",
                    versionId);
            applyReady(version, info);
            AUDIT_LOG.info("event=REVIEW_VERSION_RECONCILED versionId={} workspaceId={} result=ready",
                    versionId, version.getWorkspaceId());
        } else if (info.isErrored()) {
            log.warn("F06 F3: versionId={} đã errored trên Mux nhưng webhook không tới — áp dụng bằng đối chiếu",
                    versionId);
            applyErrored(version, info.errorMessage());
            AUDIT_LOG.info("event=REVIEW_VERSION_RECONCILED versionId={} workspaceId={} result=errored",
                    versionId, version.getWorkspaceId());
        } else {
            // Mux vẫn đang nén thật. Video dài thì lâu là đúng — KHÔNG đánh FAILED, chỉ để lần quét
            // sau hỏi lại. Đánh FAILED ở đây là chốt cửa vĩnh viễn với một video hoàn toàn khoẻ mạnh.
            log.info("F06 F3: versionId={} vẫn đang được Mux xử lý (status={}), chờ lượt sau",
                    versionId, info.status());
        }
    }

    /**
     * #47 / spec v2 §11: the uploader hears "Bản vN đã sẵn sàng để review" — in-app, after READY commits, through
     * {@link ReviewStaffNotifier}. {@code VIDEO_VERSION_UPLOADED} đã có sẵn trong enum {@code NotificationType}.
     *
     * <p><b>Spec v2 §15 thay quy tắc cũ.</b> Trước đây dòng này được ghi TRONG transaction READY và cố ý không bọc lỗi: lưu
     * thông báo hỏng ⇒ rollback cả cú lật READY ⇒ thử lại. Hệ quả thật: một lỗi vĩnh viễn (người up đã bị xoá ⇒ FK
     * Notification hỏng) giữ version ở PROCESSING mãi mãi. §15: thông báo hỏng chỉ được ghi log, hành động chính vẫn thành
     * công. Đổi lại: một thông báo có thể mất (đã log) — không còn version nào kẹt vì nó.
     */
    private void notifyUploader(ReviewVersion version, String taskId) {
        // §11 row 11-1 (English, owner 2026-10-04): "Version N is ready", with the task to open.
        staffNotifier.send(List.of(ReviewStaffNotifier.Notice.builder()
                .userId(version.getUploaderId())
                .type(NotificationType.VIDEO_VERSION_UPLOADED)
                .title(StaffNoticeText.versionTitle(version.getVersionNumber()) + " is ready for review")
                .body("The file " + StaffNoticeText.quoted(version.getFileName()) + " ("
                        + StaffNoticeText.version(version.getVersionNumber())
                        + ") finished processing and is ready for review.")
                .taskId(taskId)
                .actorId(null)
                // VX-E18: the agency's "Version ready" row decides (W5-A).
                .matrixEvent(AgencyNotificationEvent.VERSION_READY)
                .profileId(profileIdOf(version.getWorkspaceId()))
                .build()));
    }

    private void markProcessed(String webhookEventId) {
        webhookEventRepository.markProcessed(webhookEventId, LocalDateTime.now(clock));
    }

    private static String text(JsonNode root, String field) {
        JsonNode node = root.path(field);
        return node.isMissingNode() || node.isNull() ? null : node.asString();
    }
}
