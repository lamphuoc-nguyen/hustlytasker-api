package xyz.hustlytasker.review.service.impl;

import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.dto.request.CompleteUploadRequest;
import xyz.hustlytasker.review.dto.request.InitiateUploadRequest;
import xyz.hustlytasker.review.dto.request.UploadIntent;
import xyz.hustlytasker.review.dto.response.InitiateUploadResponse;
import xyz.hustlytasker.review.dto.response.TaskReviewAssetResponse;
import xyz.hustlytasker.review.dto.response.UploadStatusResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.UploadSession;
import xyz.hustlytasker.review.event.ReviewUploadCompletedEvent;
import xyz.hustlytasker.review.event.ReviewVersionReadyEvent;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.UploadSessionRepository;
import xyz.hustlytasker.review.service.ReviewUploadService;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.review.util.EditorFileScope;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.util.ReviewAssetHeadPointer;
import xyz.hustlytasker.review.util.MagicByteSniffer;
import xyz.hustlytasker.review.util.ReviewFolderPathResolver;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.review.util.ReviewVersionDiscarder;
import xyz.hustlytasker.review.storage.ReviewMediaTypes;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Giai đoạn C + D của F06.
 *
 * <p><b>Ranh giới transaction — đọc trước khi sửa:</b> mỗi endpoint là MỘT transaction, và bên trong
 * nó có vài lời gọi ra R2. Ký URL (presign) là phép tính cục bộ, không đi mạng; chỉ
 * {@code createMultipartUpload}, {@code completeMultipartUpload}, {@code headObject},
 * {@code abortMultipartUpload} là gọi mạng thật. Chúng giữ connection DB trong lúc chờ mạng — chấp
 * nhận được vì chúng nhanh và số lượng ít, nhưng đừng thêm lời gọi mạng nào nữa vào đây mà không cân
 * lại pool (VPS 2GB).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewUploadServiceImpl implements ReviewUploadService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** Trần KỸ THUẬT của R2/S3, không phải ngưỡng nghiệp vụ — A5 chốt không giới hạn dung lượng. */
    private static final long MAX_OBJECT_BYTES = 5L * 1024 * 1024 * 1024 * 1024; // 5TB
    private static final int MAX_PARTS = 10_000;

    private final ReviewProperties properties;
    private final ReviewAccessGuard accessGuard;
    private final ReviewFolderPathResolver folderPathResolver;
    private final ReviewFolderRepository folderRepository;
    private final ReviewAssetRepository assetRepository;
    private final ReviewVersionRepository versionRepository;
    private final ReviewSendPolicy reviewSendPolicy;
    private final UploadSessionRepository uploadSessionRepository;
    private final TaskRepository taskRepository;
    private final TaskAccessGuard taskAccessGuard;
    private final xyz.hustlytasker.task.util.StartGate startGate;
    private final RateLimitService rateLimitService;
    private final R2Storage r2Storage;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final ReviewVersionDiscarder versionDiscarder;
    /** OC C4 — luật head chung của RV H cho ảnh READY. */
    private final ReviewAssetHeadPointer headPointer;
    private final EntitlementsService entitlementsService;
    private final QuotaService quotaService;
    private final WorkspaceRepository workspaceRepository;
    private final ReviewImagePreviewGenerator previewGenerator;
    private final EditorFileScope editorFileScope;
    // Spec v2 §9.1: an image/PDF READY is a READY like a video's — V7's revoke in this transaction, the trashed row (§14).
    private final xyz.hustlytasker.review.util.ClientLinkRevoker clientLinkRevoker;
    private final xyz.hustlytasker.review.service.TaskSyncService taskSyncService;
    // W7 (spec v2 §7.2 T2): the staff review page shows the server's reopen time — the same reading as the job and /r/.
    private final xyz.hustlytasker.review.service.ClientFeedbackReopenService clientFeedbackReopenService;

    // ================================================================================ C1 / C2

    @Override
    @Transactional
    public InitiateUploadResponse initiateUpload(String userId,
                                                 InitiateUploadRequest request,
                                                 String idempotencyKey,
                                                 boolean taskHandoff) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new AppException(ErrorCode.REVIEW_IDEMPOTENCY_KEY_REQUIRED);
        }
        // Idempotency-Key của UploadSession là UNIQUE TOÀN CỤC (V1:3476), không phải unique theo user.
        // Lưu thô chuỗi client gửi lên thì 2 user vô tình trùng key sẽ đá nhau — và người thứ hai nhận
        // được presigned URL trỏ vào file của người thứ nhất. Hoá key theo userId để chuyện đó không
        // thể xảy ra dù client đặt key kiểu gì.
        String scopedKey = userId + ":" + idempotencyKey;

        Optional<UploadSession> existing = uploadSessionRepository.findByIdempotencyKey(scopedKey);
        if (existing.isPresent()) {
            return resign(existing.get(), userId);
        }

        accessGuard.requireActiveWorkspaceAccess(userId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        // Editor scope: besides their task's own deliverable (the handoff path), an editor uploads into Storage only inside
        // the folders they can open — their tasks' and projects' folders. Admins: no scope.
        Optional<EditorFileScope.Scope> editorScope = taskHandoff
                ? Optional.empty()
                : editorFileScope.of(userId, request.getWorkspaceId());

        if (!rateLimitService.isReviewUploadInitiateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // F17 E: khoá ghi theo gói + trần dung lượng (byte thập phân, file còn sống, cộng dồn qua pool; trần riêng khi TRIALING — D3.2).
        String billingProfileId = workspaceRepository.findById(request.getWorkspaceId())
                .map(Workspace::getProfileId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        entitlementsService.assertWriteAllowed(billingProfileId);
        // N82: kiểm sớm, không khoá (giữ thứ tự lỗi cũ); kiểm thật dưới khoá trần ở ngay trước khi tạo version, bên dưới.
        quotaService.checkCanStore(billingProfileId, request.getSizeBytes());

        ResolvedMedia media = resolveMedia(request.getMimeType());
        ReviewMediaKind mediaKind = media.kind();
        int partSizeBytes = properties.getUpload().getPartSizeBytes();
        int partsTotal = requireWithinTechnicalLimits(request.getSizeBytes(), partSizeBytes);

        UploadTarget explicitTarget = requireTargetShape(request, taskHandoff);
        if (taskHandoff) {
            requireTaskHandoffAllowed(userId, request);
        } else if (!isBlank(request.getTaskId())) {
            requireTaskInWorkspace(request);
        }

        if (explicitTarget == UploadTarget.NONE && editorScope.isPresent()) {
            // No folder named: the workspace root (admins only), or the task's folder — which must be one of theirs.
            if (isBlank(request.getTaskId())) {
                throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
            }
            if (!editorScope.get().taskIds().contains(request.getTaskId())) {
                throw new AppException(ErrorCode.TASK_NOT_FOUND);
            }
        }

        AssetTarget target = switch (explicitTarget) {
            case FOLDER -> {
                ReviewFolder folder = requireLiveTargetFolder(request);
                editorFileScope.requireOpen(editorScope, folder);
                // An editor never files into a colleague's task folder (it is "open" when it sits under one of their
                // projects): the same "not found" as a folder they cannot open.
                if (editorScope.isPresent() && folder.getTaskId() != null
                        && !editorScope.get().taskIds().contains(folder.getTaskId())) {
                    throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
                }
                // Legacy (no intent): dropping into a task folder links the new asset to that task (sync runs on READY).
                // Video-review R6: a Storage upload with an explicit intent is a library file — never an implicit task
                // deliverable, exactly like the pre-R6 "upload to root, then move" flow. A task gets a new version only
                // explicitly: NEW_VERSION on its asset, or the task handoff (C2).
                String folderTaskId = request.getIntent() != null ? null : folder.getTaskId();
                yield resolveAssetTarget(folder, ReviewExplorerServiceImpl.normalizeName(request.getFileName()),
                        folderTaskId, request, userId, mediaKind);
            }
            case ASSET -> {
                if (taskHandoff) {
                    // Video-review R6 (spec §3.7): "New version" on the task's review page names the task's own output,
                    // so a different file name still becomes its next version. Anything else stays 1327.
                    yield new AssetTarget(lockTaskOwnAsset(request, mediaKind), false);
                }
                ReviewAsset asset = lockLiveTargetAsset(request, mediaKind);
                editorFileScope.requireVisible(editorScope, asset);
                yield new AssetTarget(asset, false);
            }
            case NONE -> resolveAssetTarget(resolveFolder(request, userId, taskHandoff), request.getFileName(),
                    request.getTaskId(), request, userId, mediaKind);
        };

        // N82: khoá trần dung lượng SAU khoá asset đích (lockLiveTargetAsset), cùng thứ tự với copy (asset nguồn rồi mới tới trần),
        // nên một version mới song song lượt copy cùng asset không deadlock. Version PENDING dưới đây giữ chỗ tới hết transaction.
        quotaService.assertCanStore(billingProfileId, request.getSizeBytes());
        ReviewVersion version = createVersion(target.asset(), request, media, userId);
        // r2Key cần versionId, mà versionId chỉ có sau khi insert — nên đây là hai bước, không phải
        // một. Ghi lại tường minh bằng saveAndFlush thay vì trông vào dirty-checking: bên dưới có
        // @Modifying(clearAutomatically = true), và một thay đổi chưa flush sẽ biến mất không dấu vết
        // khi persistence context bị clear.
        String r2Key = buildR2Key(request.getWorkspaceId(), target.asset().getId(), version.getId(), request.getFileName());
        version.setR2Key(r2Key);
        version = versionRepository.saveAndFlush(version);

        UploadSession session = createSession(version, r2Key, request, partSizeBytes, partsTotal, scopedKey);

        // R5/A14: counter phi chuẩn hoá của folder. itemCount chỉ tăng khi có asset MỚI (version thứ 2
        // của cùng một file không phải một mục mới trong folder), còn totalSizeBytes tăng theo mọi
        // version vì mọi version đều thật sự chiếm chỗ trên R2.
        // RV H2: byte cộng vào thư mục của asset đích (đích assetId có thể nằm ở bất kỳ đâu trong cây).
        folderRepository.addToCounters(target.asset().getFolderId(), target.isNewAsset() ? 1 : 0, request.getSizeBytes());

        AUDIT_LOG.info("event=REVIEW_UPLOAD_INITIATE userId={} workspaceId={} assetId={} versionId={} taskId={} parts={} target={}",
                userId, request.getWorkspaceId(), target.asset().getId(), version.getId(), request.getTaskId(), partsTotal,
                explicitTarget);

        return buildInitiateResponse(target.asset(), version, session, false);
    }

    /**
     * Sequence #16: gửi lại cùng Idempotency-Key ⇒ KÝ LẠI url cho phiên cũ, không tạo phiên mới.
     * Đây là đường phục hồi khi presigned URL hết hạn giữa chừng (loop #4 của diagram).
     */
    private InitiateUploadResponse resign(UploadSession session, String userId) {
        ReviewVersion version = versionRepository.findById(session.getVersionId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_UPLOAD_SESSION_NOT_FOUND));
        // AF C5: scopedKey đã hoá theo userId nên chỉ chính người up tới được đây — guard chung vẫn đi đúng một đường với
        // complete/abort/poll để luật "phiên thuộc về người up" không phụ thuộc cách băm key.
        accessGuard.requireOwnSessionAccess(userId, version.getWorkspaceId(), version.getUploaderId());
        // Cùng lý do như completeUpload: ký lại URL là mở lại cánh cửa ghi nội dung mới, không phải
        // một thao tác đọc.
        accessGuard.requireActiveWorkspace(version.getWorkspaceId());

        if (session.getCompletedAt() != null || session.getAbortedAt() != null
                || version.getPipelineStatus() != ReviewPipelineStatus.UPLOADING) {
            // Key đã dùng cho một phiên đã đóng. KHÔNG âm thầm mở phiên mới dưới cùng key: client sẽ
            // tưởng mình đang tiếp tục cái cũ. Nó phải sinh key mới cho lần upload mới.
            throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
        }

        ReviewAsset asset = assetRepository.findById(version.getAssetId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_UPLOAD_SESSION_NOT_FOUND));

        // Gia hạn cửa sổ sống cùng lúc với việc ký lại: một URL còn hạn trong khi session đã hết hạn
        // là vô dụng, và ngược lại.
        session.setExpiresAt(LocalDateTime.now(clock).plusHours(properties.getUpload().getSessionTtlHours()));
        return buildInitiateResponse(asset, version, session, true);
    }

    /**
     * AF C1 (D-AF-11): ảnh phải thuộc allowlist {@link ReviewMediaTypes} — trước bản vá mọi tiền tố {@code image/} vào như ảnh,
     * kể cả {@code image/svg+xml}. Mime ảnh lưu dạng chuẩn ({@code image/jpg} ⇒ {@code image/jpeg}); video giữ nguyên mime khai.
     */
    private ResolvedMedia resolveMedia(String mimeType) {
        String normalized = mimeType.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("video/")) {
            return new ResolvedMedia(ReviewMediaKind.VIDEO, mimeType);
        }
        String image = ReviewMediaTypes.canonicalImageMime(mimeType);
        if (image != null) {
            return new ResolvedMedia(ReviewMediaKind.IMAGE, image);
        }
        // VX-E07: a PDF is reviewed page by page. Declared type is only the first filter — the bytes are sniffed at complete.
        if (ReviewMediaTypes.isPdf(mimeType)) {
            return new ResolvedMedia(ReviewMediaKind.PDF, ReviewMediaTypes.PDF);
        }
        // A4 nhận MỌI ĐỊNH DẠNG video, nhưng "mọi định dạng" vẫn phải là video. mimeType do client
        // khai nên đây mới chỉ là bộ lọc thô; bộ lọc thật là magic-byte sniff sau khi file đã lên R2.
        throw new AppException(ErrorCode.REVIEW_UNSUPPORTED_MEDIA);
    }

    /**
     * A5 chốt KHÔNG có trần dung lượng nghiệp vụ. Hai điều kiện dưới đây là trần VẬT LÝ của R2/S3 —
     * vượt qua thì không phải "ta từ chối" mà là "kho lưu trữ không nhận được". Ghi lại cảnh báo đã
     * nêu khi chốt A5: một lần kéo nhầm file master thô sẽ nằm lại cả R2 lẫn Mux và tính tiền hàng
     * tháng, không ai biết cho tới lúc xem hoá đơn.
     */
    private int requireWithinTechnicalLimits(long sizeBytes, int partSizeBytes) {
        if (sizeBytes > MAX_OBJECT_BYTES) {
            throw new AppException(ErrorCode.REVIEW_FILE_TOO_LARGE);
        }
        long parts = (sizeBytes + partSizeBytes - 1) / partSizeBytes;
        if (parts > MAX_PARTS) {
            throw new AppException(ErrorCode.REVIEW_FILE_TOO_LARGE);
        }
        return (int) Math.max(parts, 1);
    }

    /**
     * Sequence #10: chỉ người ĐANG được giao task mới được nộp sản phẩm cho task đó.
     *
     * <p>Mọi lý do từ chối trả về cùng một mã: task không tồn tại, task của workspace khác, hay người
     * khác đang giữ task — phân biệt được là biến endpoint thành máy dò taskId có thật.
     */
    private void requireTaskHandoffAllowed(String userId, InitiateUploadRequest request) {
        if (request.getTaskId() == null || request.getTaskId().isBlank()) {
            throw new AppException(ErrorCode.REVIEW_TASK_HANDOFF_DENIED);
        }
        Task task = taskRepository.findByIdAndWorkspaceId(request.getTaskId(), request.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_TASK_HANDOFF_DENIED));
        if (!userId.equals(task.getAssigneeId())) {
            throw new AppException(ErrorCode.REVIEW_TASK_HANDOFF_DENIED);
        }
    }

    private enum UploadTarget { NONE, FOLDER, ASSET }

    /**
     * RV H2 — đích tường minh ở C1: đúng một cái, không kèm {@code taskId} (task đi theo thư mục / asset đích).
     *
     * <p>Video-review R6 (spec §3.7): C2 (the task handoff) may name an {@code assetId} — the task's own output, checked in
     * {@link #lockTaskOwnAsset} — but never a folder. The explicit intent is checked on both routes:
     * {@link UploadIntent#NEW_VERSION} needs an {@code assetId}, {@link UploadIntent#NEW_ASSET} must not carry one.
     */
    private static UploadTarget requireTargetShape(InitiateUploadRequest request, boolean taskHandoff) {
        boolean toFolder = !isBlank(request.getFolderId());
        boolean toAsset = !isBlank(request.getAssetId());
        UploadIntent intent = request.getIntent();
        if ((intent == UploadIntent.NEW_VERSION && !toAsset) || (intent == UploadIntent.NEW_ASSET && toAsset)) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_TARGET_INVALID);
        }
        if (taskHandoff) {
            if (toFolder) {
                throw new AppException(ErrorCode.REVIEW_UPLOAD_TARGET_INVALID);
            }
            return toAsset ? UploadTarget.ASSET : UploadTarget.NONE;
        }
        if (!toFolder && !toAsset) {
            return UploadTarget.NONE;
        }
        if ((toFolder && toAsset) || !isBlank(request.getTaskId())) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_TARGET_INVALID);
        }
        return toFolder ? UploadTarget.FOLDER : UploadTarget.ASSET;
    }

    /**
     * Video-review R6 — C2's explicit target: a live asset of this workspace that belongs to the very task being handed
     * over. Missing, binned, foreign or another task's asset all answer the same 1327 (the handoff never probes ids); the
     * media kind is checked after, as on C1 (1328). Locked first for the same reason as {@link #lockLiveTargetAsset}.
     */
    private ReviewAsset lockTaskOwnAsset(InitiateUploadRequest request, ReviewMediaKind mediaKind) {
        ReviewAsset asset = assetRepository.findAndLockById(request.getAssetId())
                .filter(a -> a.getDeletedAt() == null
                        && request.getWorkspaceId().equals(a.getWorkspaceId())
                        && request.getTaskId().equals(a.getTaskId()))
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_UPLOAD_TARGET_INVALID));
        if (asset.getMediaKind() != mediaKind) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_MEDIA_KIND_MISMATCH);
        }
        return asset;
    }

    /**
     * RV H2 ({@code RV-27}) — trước đây C1 nhận {@code taskId} bất kỳ: mọi thành viên gắn được asset và dựng được thư mục
     * task cho một chuỗi không phải task, hoặc cho task của workspace khác. Một mã cho "không có" và "của workspace khác".
     */
    private void requireTaskInWorkspace(InitiateUploadRequest request) {
        if (taskRepository.findByIdAndWorkspaceId(request.getTaskId(), request.getWorkspaceId()).isEmpty()) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
    }

    private ReviewFolder requireLiveTargetFolder(InitiateUploadRequest request) {
        return folderRepository.findByIdAndDeletedAtIsNull(request.getFolderId())
                .filter(f -> request.getWorkspaceId().equals(f.getWorkspaceId()))
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
    }

    /**
     * RV H2 — khoá hàng asset TRƯỚC rồi mới kiểm: {@code findAndLockById} trả bản đang nằm trong persistence context nếu
     * asset đã được nạp trước đó, nên "nạp → kiểm → khoá" sẽ kiểm trên {@code deletedAt} cũ. {@link #createVersion} khoá
     * lại cùng hàng trong cùng transaction — không chờ, không vòng khoá.
     */
    private ReviewAsset lockLiveTargetAsset(InitiateUploadRequest request, ReviewMediaKind mediaKind) {
        ReviewAsset asset = assetRepository.findAndLockById(request.getAssetId())
                .filter(a -> a.getDeletedAt() == null && request.getWorkspaceId().equals(a.getWorkspaceId()))
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        if (asset.getMediaKind() != mediaKind) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_MEDIA_KIND_MISMATCH);
        }
        return asset;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private ReviewFolder resolveFolder(InitiateUploadRequest request, String userId, boolean taskHandoff) {
        ReviewFolder root = folderPathResolver.ensureRootFolder(request.getWorkspaceId(), userId);
        boolean intoTaskFolder = taskHandoff
                || (request.getTaskId() != null && !request.getTaskId().isBlank());
        if (!intoTaskFolder) {
            return root;
        }
        return folderPathResolver.ensureTaskFolder(root, request.getTaskId(), userId);
    }

    /**
     * File trùng tên trong cùng folder KHÔNG phải lỗi — đó chính là ngữ nghĩa "version mới của cùng
     * một asset" (unique index {@code review_asset_name_per_folder}).
     *
     * <p>Đua nhau tạo asset cùng tên thì người thua nhận 409 chứ không được tự đọc lại: trong Postgres
     * một câu lệnh lỗi làm hỏng cả transaction, nên "bắt rồi đọc lại tại chỗ" là ảo tưởng. Khác với
     * folder (nơi đường đua xảy ra ở MỌI lần upload nên đáng để tách transaction riêng), va chạm ở
     * đây đòi hai người up trùng tên file trong cùng một khoảnh khắc — 409 rồi client thử lại là đủ,
     * và lần thử lại sẽ tìm thấy asset đã tồn tại.
     */
    private AssetTarget resolveAssetTarget(ReviewFolder folder,
                                           String assetName,
                                           String taskId,
                                           InitiateUploadRequest request,
                                           String userId,
                                           ReviewMediaKind mediaKind) {
        String name = assetName;
        if (request.getIntent() == UploadIntent.NEW_ASSET) {
            // Video-review R6 (V14): an explicit new file is never stacked by name — a taken name gets " (n)" before the
            // extension, the same rule as Storage copy (ReviewExplorerServiceImpl#uniqueFileName).
            name = ReviewExplorerServiceImpl.uniqueFileName(assetName,
                    new HashSet<>(assetRepository.findLiveLowerNamesInFolder(request.getWorkspaceId(), folder.getId())));
        } else {
            Optional<ReviewAsset> existing = assetRepository
                    .findByFolderIdAndNameIgnoreCaseAndDeletedAtIsNull(folder.getId(), assetName);
            if (existing.isPresent()) {
                return new AssetTarget(existing.get(), false);
            }
        }
        ReviewAsset asset = ReviewAsset.builder()
                .folderId(folder.getId())
                .workspaceId(request.getWorkspaceId())
                .taskId(taskId)
                .name(name)
                .mediaKind(mediaKind)
                .createdById(userId)
                .build();
        try {
            return new AssetTarget(assetRepository.saveAndFlush(asset), true);
        } catch (DataIntegrityViolationException e) {
            log.warn("F06: đua nhau tạo asset trùng tên trong folder {} — trả 409 để client thử lại", folder.getId());
            throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
        }
    }

    /**
     * Cấp {@code versionNumber} dưới khoá bi quan trên hàng {@code ReviewAsset}.
     *
     * <p>{@code MAX+1} vốn là công thức đua được, và {@code ReviewVersion_assetId_versionNumber_key}
     * sẽ bắt được kẻ thua — nhưng bắt bằng constraint nghĩa là transaction đã hỏng và không retry tại
     * chỗ được. Khoá hàng asset lại thì hai lần upload cùng asset xếp hàng nối đuôi, không ai va
     * constraint và không cần vòng retry nào. Tranh chấp chỉ trong phạm vi MỘT asset nên không ảnh
     * hưởng phần còn lại của hệ thống.
     */
    private ReviewVersion createVersion(ReviewAsset asset,
                                        InitiateUploadRequest request,
                                        ResolvedMedia media,
                                        String userId) {
        assetRepository.findAndLockById(asset.getId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID));
        int versionNumber = versionRepository.currentMaxVersionNumber(asset.getId()) + 1;

        ReviewVersion version = ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(versionNumber)
                .workspaceId(request.getWorkspaceId())
                .fileName(request.getFileName())
                .mediaKind(media.kind())
                .mimeType(media.mimeType())
                .sizeBytes(request.getSizeBytes())
                .pipelineStatus(ReviewPipelineStatus.UPLOADING)
                .reviewState(ReviewState.DRAFT)
                .uploaderId(userId)
                .build();
        return versionRepository.saveAndFlush(version);
    }

    private UploadSession createSession(ReviewVersion version,
                                        String r2Key,
                                        InitiateUploadRequest request,
                                        int partSizeBytes,
                                        int partsTotal,
                                        String scopedKey) {
        boolean multipart = partsTotal > 1;
        String uploadId = multipart
                ? r2Storage.createMultipartUpload(r2Key, version.getMimeType())
                : R2Storage.SINGLE_PART_UPLOAD_ID;

        UploadSession session = UploadSession.builder()
                .versionId(version.getId())
                .idempotencyKey(scopedKey)
                .r2Key(r2Key)
                .r2UploadId(uploadId)
                .partSizeBytes(partSizeBytes)
                .partsTotal(partsTotal)
                .expiresAt(LocalDateTime.now(clock).plusHours(properties.getUpload().getSessionTtlHours()))
                .createdAt(LocalDateTime.now(clock))
                .build();
        return uploadSessionRepository.saveAndFlush(session);
    }

    /**
     * workspaceId đứng đầu key để sau này dọn/áp lifecycle rule theo workspace làm được bằng prefix,
     * không phải quét cả bucket. versionId nằm trong key để hai version của cùng một file không bao
     * giờ đè lên nhau.
     */
    private String buildR2Key(String workspaceId, String assetId, String versionId, String fileName) {
        return "reviews/" + workspaceId + "/" + assetId + "/" + versionId + "/" + sanitizeFileName(fileName);
    }

    /** Tên file do người dùng đặt đi thẳng vào key của object — phải chặn cả ký tự lạ lẫn "../". */
    private static String sanitizeFileName(String fileName) {
        String cleaned = fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.isBlank() ? "file" : cleaned;
    }

    private InitiateUploadResponse buildInitiateResponse(ReviewAsset asset,
                                                         ReviewVersion version,
                                                         UploadSession session,
                                                         boolean reused) {
        Duration ttl = Duration.ofHours(properties.getUpload().getSessionTtlHours());
        List<InitiateUploadResponse.PresignedPart> parts;
        Map<String, String> requiredHeaders;
        if (R2Storage.SINGLE_PART_UPLOAD_ID.equals(session.getR2UploadId())) {
            // OC C5: cùng chuỗi đã đưa vào chữ ký ở dưới — một nguồn, không để FE tự đoán.
            requiredHeaders = Map.of("Content-Type", version.getMimeType());
            parts = List.of(InitiateUploadResponse.PresignedPart.builder()
                    .partNumber(1)
                    .url(r2Storage.presignPutObject(session.getR2Key(), version.getMimeType(), ttl))
                    .build());
        } else {
            requiredHeaders = Map.of();
            parts = r2Storage
                    .presignUploadParts(session.getR2Key(), session.getR2UploadId(), session.getPartsTotal(), ttl)
                    .stream()
                    .map(part -> InitiateUploadResponse.PresignedPart.builder()
                            .partNumber(part.partNumber())
                            .url(part.url())
                            .build())
                    .toList();
        }
        return InitiateUploadResponse.builder()
                .assetId(asset.getId())
                .versionId(version.getId())
                .versionNumber(version.getVersionNumber())
                .uploadSessionId(session.getId())
                .partSizeBytes(session.getPartSizeBytes())
                .partsTotal(session.getPartsTotal())
                .parts(parts)
                .requiredHeaders(requiredHeaders)
                .expiresAt(session.getExpiresAt())
                .reused(reused)
                .build();
    }

    // ================================================================================ D1

    /**
     * AF A1.1 — ném từ {@link #requireStoredSizeMatchesDeclaration}; là {@code AppException} nên GlobalExceptionHandler
     * trả 1339 như thường, nhưng được {@code noRollbackFor} ở {@link #completeUpload} để FAILED + phiên đóng + object đã
     * xoá được COMMIT. Rollback ở đây là sai: nó trả version về UPLOADING và mở cửa "thử lại" trên một object đã không còn.
     */
    static final class SizeMismatchException extends AppException {
        SizeMismatchException() {
            super(ErrorCode.REVIEW_UPLOAD_SIZE_MISMATCH);
        }
    }

    /** AF C1 — ném từ {@link #requireStoredBytesAreAnImage}; cùng lý do {@code noRollbackFor} với {@link SizeMismatchException}. */
    static final class NotAnImageException extends AppException {
        NotAnImageException() {
            super(ErrorCode.REVIEW_UNSUPPORTED_MEDIA);
        }
    }

    @Override
    @Transactional(noRollbackFor = {SizeMismatchException.class, NotAnImageException.class})
    public UploadStatusResponse completeUpload(String userId, String uploadSessionId, CompleteUploadRequest request) {
        Loaded loaded = loadForCaller(userId, uploadSessionId);
        UploadSession session = loaded.session();
        ReviewVersion version = loaded.version();
        // F08 F6 (bảng rule × path, 2026-08-26): initiate kiểm ACTIVE nhưng complete thì không —
        // tức workspace trong thùng rác vẫn nhận được nội dung mới. Xem javadoc
        // ReviewAccessGuard.requireActiveWorkspace. abortUpload cố ý KHÔNG có dòng này: huỷ là dọn
        // dẹp, chặn nó chỉ để lại rác cho janitor mà không ngăn được thiệt hại nào.
        Workspace completeWorkspace = accessGuard.requireActiveWorkspace(version.getWorkspaceId());
        // F17 F: initiate đã kiểm trần + khoá ghi; complete kiểm lại khoá ghi (gói có thể rơi vào GRACE giữa hai bước).
        // Trần dung lượng KHÔNG kiểm lại ở đây: byte đã được "đặt chỗ" lúc initiate với sizeBytes khai báo — và AF A1.1
        // (requireStoredSizeMatchesDeclaration) bảo đảm số đã đặt chỗ ĐÚNG BẰNG số byte thật nằm trên R2.
        entitlementsService.assertWriteAllowed(completeWorkspace.getProfileId());

        if (session.getAbortedAt() != null || session.getCompletedAt() != null) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
        }
        if (LocalDateTime.now(clock).isAfter(session.getExpiresAt())) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_EXPIRED);
        }

        // OC C4 (ảnh): ảnh READY ngay trong request này và trỏ head ⇒ khoá hàng asset TRƯỚC khi claim version — cùng thứ tự
        // asset → version với thùng rác / webhook READY, và hai ảnh của cùng asset complete nối tiếp nên repoint thấy nhau.
        if (version.getMediaKind() == ReviewMediaKind.IMAGE || version.getMediaKind() == ReviewMediaKind.PDF) {
            assetRepository.findAndLockById(version.getAssetId());
        }

        // #20: claim atomic TRƯỚC khi gọi R2. N request cùng complete một phiên thì đúng một cái
        // thắng — cái thua thấy 0 dòng và nhận 409, không cái nào chạy finalize hai lần.
        if (versionRepository.casClaimUploaded(version.getId()) == 0) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
        }

        Finalized finalized = finalizeOnR2(session, version, request);
        requireStoredSizeMatchesDeclaration(session, version, finalized);
        promoteToFinalKey(session, version, finalized.promoted());
        if (version.getMediaKind() == ReviewMediaKind.IMAGE || version.getMediaKind() == ReviewMediaKind.PDF) {
            requireStoredBytesAreAnImage(session, version);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        uploadSessionRepository.markCompleted(session.getId(), now);
        driveCompletion(version, now);

        AUDIT_LOG.info("event=REVIEW_UPLOAD_COMPLETE userId={} workspaceId={} versionId={} mediaKind={}",
                userId, version.getWorkspaceId(), version.getId(), version.getMediaKind());

        return getUploadStatus(userId, uploadSessionId);
    }

    /**
     * #21-23 và edge2 — đoạn dễ sai nhất của cả F06.
     *
     * <p>Claim đã chạy ở trên, nên nếu R2 lỗi mà state không quay về {@code UPLOADING} thì version
     * kẹt vĩnh viễn: client mất quyền thử lại (claim chỉ chạy từ UPLOADING) và không đường code nào
     * finalize lại được.
     *
     * <p>Ở thiết kế hiện tại, {@code AppException} ném ra sẽ rollback cả transaction nên riêng việc
     * đó cũng đủ đưa state về UPLOADING. {@code revertFinalizeClaim} vẫn được gọi tường minh để bất
     * biến này được viết ra ở đúng chỗ nó phải đúng — ranh giới transaction là loại thứ hay bị đổi về
     * sau, và khi đổi thì không ai suy lại chuỗi lập luận trên. Test F4 kiểm KẾT QUẢ (state UPLOADING
     * + 502), không kiểm cơ chế, nên nó vẫn đúng dù sau này bỏ một trong hai lớp.
     */
    private Finalized finalizeOnR2(UploadSession session, ReviewVersion version, CompleteUploadRequest request) {
        try {
            if (!R2Storage.SINGLE_PART_UPLOAD_ID.equals(session.getR2UploadId())) {
                try {
                    r2Storage.completeMultipartUpload(
                            session.getR2Key(), session.getR2UploadId(), toUploadedParts(session, request));
                } catch (RuntimeException e) {
                    Finalized earlier = assembledByEarlierAttempt(session);
                    if (earlier == null) {
                        throw e;
                    }
                    log.warn("OC C2 (N50): versionId={} uploadId={} đã đóng nhưng object đã ghép ở lượt trước (promoted={}) — đi tiếp",
                            version.getId(), session.getR2UploadId(), earlier.promoted());
                    return earlier;
                }
            }
            // Single-part: object phải có sẵn. Multipart: head SAU khi ghép để lấy kích thước thật cho AF A1.1.
            return new Finalized(r2Storage.headObject(session.getR2Key())
                    .orElseThrow(() -> new IllegalStateException("R2 chưa thấy object " + session.getR2Key())),
                    session.getR2Key(), false);
        } catch (AppException e) {
            versionRepository.revertFinalizeClaim(version.getId());
            throw e;
        } catch (RuntimeException e) {
            versionRepository.revertFinalizeClaim(version.getId());
            log.error("F06: R2 finalize lỗi cho versionId={} key={}", version.getId(), session.getR2Key(), e);
            throw new AppException(ErrorCode.REVIEW_UPSTREAM_ERROR);
        }
    }

    /**
     * Kết quả của {@link #finalizeOnR2}: object thật đang nằm ở {@code key}; {@code promoted} ⇒ lượt trước đã copy sang key cuối
     * và xoá staging (OC C2), {@link #promoteToFinalKey} không copy lại.
     */
    private record Finalized(R2Storage.StoredObject stored, String key, boolean promoted) {
    }

    /**
     * <b>OC C2 (N50).</b> {@code completeMultipartUpload} lỗi — thường là {@code NoSuchUpload} vì lượt complete trước đã ghép
     * xong rồi một bước SAU lỗi (copy key cuối, ghi DB) và rollback về UPLOADING. uploadId đã đóng ở R2 nên gọi lại không bao giờ
     * thành công: trước C2 đó là 502 vĩnh viễn. Multipart chỉ sinh object ở key khi ghép xong (part lẻ không phải object), nên
     * object có ở staging ⇒ đã ghép; staging không còn mà key cuối có ⇒ lượt trước đã copy xong. Không có cả hai ⇒ {@code null},
     * caller giữ 502 như cũ. Kích thước vẫn qua AF A1.1 ở bước sau — đường thử lại không phải cửa lách.
     */
    private Finalized assembledByEarlierAttempt(UploadSession session) {
        String staging = session.getR2Key();
        R2Storage.StoredObject atStaging = r2Storage.headObject(staging).orElse(null);
        if (atStaging != null) {
            return new Finalized(atStaging, staging, false);
        }
        String finalKey = finalKeyFor(staging);
        return r2Storage.headObject(finalKey).map(stored -> new Finalized(stored, finalKey, true)).orElse(null);
    }

    /**
     * AF A1.1 (D-AF-1, OPEN_ITEMS N43 (1)). Quota "đặt chỗ" theo {@code sizeBytes} client khai ở initiate, còn presigned PUT
     * không ký {@code Content-Length} — số khai chỉ là lời hứa, và đây là chỗ duy nhất kiểm lời hứa ấy bằng số thật của R2.
     * Khai 1 byte rồi PUT 5 GB là qua cổng trần trước bản vá. Lệch (dù nhỏ hơn: part ngắn, PUT đứt giữa chừng) ⇒ xoá object,
     * đóng phiên, version FAILED, ném {@link SizeMismatchException} (không rollback — xem javadoc của nó). Không gọi
     * {@code assertCanStore} lần hai: usage = SUM {@code sizeBytes} của version còn sống, và số ấy vừa được chứng minh là số thật.
     */
    private void requireStoredSizeMatchesDeclaration(UploadSession session, ReviewVersion version, Finalized finalized) {
        R2Storage.StoredObject stored = finalized.stored();
        long declared = version.getSizeBytes() == null ? -1L : version.getSizeBytes();
        if (stored.sizeBytes() == declared) {
            return;
        }
        String reason = "Kích thước tệp trên kho (" + stored.sizeBytes() + " byte) không khớp số khai báo (" + declared + " byte)";
        log.warn("AF A1.1: versionId={} key={} {} — xoá object, đánh FAILED", version.getId(), session.getR2Key(), reason);
        r2Storage.deleteObject(finalized.key());
        uploadSessionRepository.markAborted(session.getId(), LocalDateTime.now(clock));
        versionRepository.casFailed(version.getId(), reason, LocalDateTime.now(clock));
        AUDIT_LOG.info("event=REVIEW_UPLOAD_SIZE_MISMATCH userId={} workspaceId={} versionId={} declared={} actual={}",
                version.getUploaderId(), version.getWorkspaceId(), version.getId(), declared, stored.sizeBytes());
        throw new SizeMismatchException();
    }

    /**
     * AF A1.3 (D-AF-2). Link PUT sống 24 giờ, nên sau khi version READY kẻ giữ link vẫn PUT lại lên cùng key và TRÁO nội dung
     * khách đang xem (link khách, Mux ingest, nút tải đều đọc {@code r2Key}). Copy server-side sang key cuối (byte không qua
     * VPS — xem {@link R2Storage#copyObject}), xoá key staging, {@code r2Key} trỏ key cuối; {@code UploadSession.r2Key} giữ
     * key staging để janitor/abort vẫn biết dọn gì. R2 lỗi ⇒ trả claim về UPLOADING + 502 như finalize — client thử lại được
     * với single-part; multipart đã ghép thì lượt sau nổ NoSuchUpload (hạn chế đã có từ trước bản vá, ghi OPEN_ITEMS).
     */
    private void promoteToFinalKey(UploadSession session, ReviewVersion version, boolean alreadyPromoted) {
        String finalKey = finalKeyFor(session.getR2Key());
        if (alreadyPromoted) {
            // OC C2: lượt trước đã copy + xoá staging; chỉ còn trỏ r2Key (câu UPDATE đó đã bị rollback cùng lượt ấy).
            versionRepository.updateR2Key(version.getId(), finalKey);
            version.setR2Key(finalKey);
            return;
        }
        try {
            r2Storage.copyObject(session.getR2Key(), finalKey);
            r2Storage.deleteObject(session.getR2Key());
        } catch (RuntimeException e) {
            versionRepository.revertFinalizeClaim(version.getId());
            log.error("AF A1.3: R2 copy sang key cuối lỗi cho versionId={} key={}", version.getId(), session.getR2Key(), e);
            throw new AppException(ErrorCode.REVIEW_UPSTREAM_ERROR);
        }
        versionRepository.updateR2Key(version.getId(), finalKey);
        version.setR2Key(finalKey);
    }

    /** {@code reviews/{ws}/{asset}/{version}/{tên}} ⇒ {@code reviews/{ws}/{asset}/{version}/final/{tên}} — cùng thư mục version, không đụng key nào khác. */
    static String finalKeyFor(String stagingKey) {
        int slash = stagingKey.lastIndexOf('/');
        return stagingKey.substring(0, slash + 1) + "final/" + stagingKey.substring(slash + 1);
    }

    /**
     * AF C1 (OPEN_ITEMS N45 (1)). Video có người gác cổng thật ở {@code dispatchToMux} (sniff rồi mới giao Mux); ảnh vào READY
     * ngay trong request này nên trước bản vá không qua sniff nào — khai {@code image/png} rồi PUT SVG có script là thành ảnh.
     * Sniff trên KEY CUỐI, sau {@link #promoteToFinalKey}: sniff key staging thì một PUT lại (link còn hạn 24 giờ) lọt vào giữa
     * sniff và copy. Sai ⇒ xoá object, đóng phiên, FAILED, ném {@link NotAnImageException} (commit, không rollback — cùng lý do
     * {@link #requireStoredSizeMatchesDeclaration}). R2 lỗi khi đọc ⇒ trả claim + 502 như bước copy (hạn chế N50 giữ nguyên).
     */
    private void requireStoredBytesAreAnImage(UploadSession session, ReviewVersion version) {
        byte[] head;
        try {
            head = r2Storage.readHead(version.getR2Key(), MagicByteSniffer.BYTES_NEEDED);
        } catch (RuntimeException e) {
            versionRepository.revertFinalizeClaim(version.getId());
            log.error("AF C1: đọc đầu file lỗi cho versionId={} key={}", version.getId(), version.getR2Key(), e);
            throw new AppException(ErrorCode.REVIEW_UPSTREAM_ERROR);
        }
        if (MagicByteSniffer.looksLike(head, version.getMediaKind())) {
            return;
        }
        log.warn("AF C1: versionId={} key={} khai ảnh nhưng nội dung không phải ảnh raster — xoá object, đánh FAILED",
                version.getId(), version.getR2Key());
        r2Storage.deleteObject(version.getR2Key());
        uploadSessionRepository.markAborted(session.getId(), LocalDateTime.now(clock));
        versionRepository.casFailed(version.getId(), version.getMediaKind() == ReviewMediaKind.PDF
                ? "Nội dung file không phải PDF hợp lệ" : "Nội dung file không phải ảnh hợp lệ", LocalDateTime.now(clock));
        AUDIT_LOG.info("event=REVIEW_VERSION_REJECTED_MAGIC_BYTES userId={} workspaceId={} versionId={} mimeType={}",
                version.getUploaderId(), version.getWorkspaceId(), version.getId(), version.getMimeType());
        throw new NotAnImageException();
    }

    private List<R2Storage.UploadedPart> toUploadedParts(UploadSession session, CompleteUploadRequest request) {
        List<CompleteUploadRequest.Part> parts = request.getParts();
        // Multipart không complete được nếu thiếu etag — server không tự biết được vì byte không đi
        // qua nó. Thiếu/thừa part cũng vậy: R2 sẽ từ chối, nên chặn sớm ở đây cho lỗi dễ đọc hơn.
        if (parts == null || parts.isEmpty() || parts.size() != session.getPartsTotal()) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
        }
        return parts.stream()
                .map(part -> new R2Storage.UploadedPart(part.getPartNumber(), part.getEtag()))
                .toList();
    }

    /**
     * #28: IMAGE sang READY ngay, VIDEO sang PROCESSING (note trong sequence, và edge3 vs edge4).
     *
     * <p>IMAGE không đi qua Mux nên {@code thumbnailKey}/{@code thumbTime} để null — A7 chốt không làm
     * thumbnail cho ảnh trong F06. Ghi lại như lỗ hổng đã biết, không phải bỏ sót.
     */
    private void driveCompletion(ReviewVersion version, LocalDateTime now) {
        // VX-E07: a PDF needs no transcoding either — ready as soon as it is stored, like an image (no raster preview).
        if (version.getMediaKind() == ReviewMediaKind.PDF) {
            if (versionRepository.casImageReady(version.getId(), ReviewState.AWAITING_REVIEW, now, now) == 0) {
                throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
            }
            promoteToCurrentVersion(version);
            return;
        }
        if (version.getMediaKind() == ReviewMediaKind.IMAGE) {
            if (versionRepository.casImageReady(version.getId(), ReviewState.AWAITING_REVIEW, now, now) == 0) {
                throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
            }
            promoteToCurrentVersion(version);
            // AF C2 (N45 (2)): preview cho link khách tắt tải — sinh sau commit trên executor riêng; hỏng/mất thì ReviewPreviewJanitor.
            previewGenerator.submitAfterCommit(version.getId());
            return;
        }
        if (versionRepository.casStartProcessing(version.getId(), now) == 0) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
        }
        // Sự kiện bền: được ghi cùng transaction này, chạy sau commit, sống sót restart (A1).
        eventPublisher.publishEvent(new ReviewUploadCompletedEvent(version.getId()));
    }

    /**
     * Ảnh vừa READY ⇒ đặt lại head theo luật chung của RV H ({@link ReviewAssetHeadPointer#repoint}: READY số lớn nhất) — nó
     * tự XOÁ {@code statusId} "đã duyệt" khi head đổi (A6/FR-A04).
     *
     * <p><b>OC C4 (cùng họ N38):</b> trước đây {@code setCurrentVersion} vô điều kiện ⇒ complete bản cũ SAU bản mới kéo head
     * lùi, xoá phê duyệt và bridge lại. Và head bị trỏ cả khi asset trong thùng rác — đường video đã bỏ điều đó ở RV-31
     * (khôi phục tự trỏ head + bridge), nay ảnh đi cùng đường.
     */
    private void promoteToCurrentVersion(ReviewVersion version) {
        // RV H2 (Q-RV-20, chủ dự án chốt 2026-09-11): ảnh READY phát ReviewVersionReadyEvent y như video ở
        // ReviewPipelineServiceImpl.applyReady — thu hồi link khách còn sống, task A5/A6/A7 về A2, báo manager. Bỏ D-RV-4
        // (link cũ sống, khách thấy ngay bản chưa duyệt). Cùng ngoại lệ: version hoặc asset trong thùng rác thì không phát;
        // asset không gắn task thì listener tự bỏ qua.
        boolean trashed = version.getDeletedAt() != null
                || assetRepository.findByIdAndDeletedAtIsNull(version.getAssetId()).isEmpty();
        if (trashed) {
            log.warn("RV H2: ảnh {} READY khi nó hoặc asset của nó đang ở thùng rác — không đồng bộ Task", version.getId());
            // §9.1 step 3 / §14 "ghi cả khi KHÔNG đổi": the same VERSION_TRASHED row as the video path (never throws).
            taskSyncService.recordReadyOnTrashedVersion(
                    version.getWorkspaceId(), version.getAssetId(), version.getId(), version.getUploaderId());
            return;
        }
        if (!headPointer.repoint(version.getWorkspaceId(), version.getAssetId()).forward()) {
            log.info("OC C4: ảnh {} READY nhưng không phải head (đã có bản số lớn hơn READY) — không bridge", version.getId());
            return;
        }
        // R5 / §9.1 step 4: the links that would now show this unapproved head die with the head move, not after commit.
        int linksRevoked = clientLinkRevoker.revokeForNewHead(version.getWorkspaceId(), version.getAssetId());
        eventPublisher.publishEvent(new ReviewVersionReadyEvent(
                version.getWorkspaceId(), version.getAssetId(), version.getId(), version.getUploaderId(),
                ReviewVersionReadyEvent.Cause.PIPELINE_READY, linksRevoked));
    }

    // ================================================================================ D2 / D3

    @Override
    @Transactional
    public UploadStatusResponse abortUpload(String userId, String uploadSessionId) {
        Loaded loaded = loadForCaller(userId, uploadSessionId);
        UploadSession session = loaded.session();
        ReviewVersion version = loaded.version();

        if (session.getCompletedAt() != null) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_STATE_INVALID);
        }

        r2Storage.abortMultipartUpload(session.getR2Key(), session.getR2UploadId());
        uploadSessionRepository.markAborted(session.getId(), LocalDateTime.now(clock));
        // OC C3 (N34(1) + N40(7)): FAILED rồi vào thùng rác ngay — trả counter thư mục đã cộng lúc initiate, không để lại asset
        // rỗng, xoá object (key phiên + key version). Trước C3 counter không bao giờ được trừ và asset rỗng nằm lại trong thư mục.
        if (versionRepository.casFailed(version.getId(), "Người dùng đã huỷ upload", LocalDateTime.now(clock)) == 1) {
            versionDiscarder.discard(version, userId);
        } else {
            r2Storage.deleteObject(session.getR2Key());
        }

        AUDIT_LOG.info("event=REVIEW_UPLOAD_ABORT userId={} workspaceId={} versionId={}",
                userId, version.getWorkspaceId(), version.getId());

        return getUploadStatus(userId, uploadSessionId);
    }

    @Override
    @Transactional(readOnly = true)
    public UploadStatusResponse getUploadStatus(String userId, String uploadSessionId) {
        Loaded loaded = loadForCaller(userId, uploadSessionId);
        ReviewVersion version = loaded.version();
        UploadSession session = loaded.session();
        return UploadStatusResponse.builder()
                .uploadSessionId(session.getId())
                .assetId(version.getAssetId())
                .versionId(version.getId())
                .versionNumber(version.getVersionNumber())
                .fileName(version.getFileName())
                .mediaKind(version.getMediaKind())
                .sizeBytes(version.getSizeBytes())
                .pipelineStatus(version.getPipelineStatus())
                .reviewState(version.getReviewState())
                .errorMessage(version.getErrorMessage())
                .uploadedAt(version.getUploadedAt())
                .readyAt(version.getReadyAt())
                .expiresAt(session.getExpiresAt())
                .completedAt(session.getCompletedAt())
                .abortedAt(session.getAbortedAt())
                .build();
    }

    // ================================================================================ Task lookup

    /**
     * Xem javadoc {@link TaskReviewAssetResponse} / {@link ReviewUploadService#getReviewAssetForTask}.
     * Guard dùng {@link TaskAccessGuard} (module {@code task}) chứ không phải {@link ReviewAccessGuard}:
     * caller tra theo taskId, không theo tài nguyên review nào, nên phải đi qua đúng guard IDOR mà
     * mọi endpoint {@code /tasks/{taskId}} khác dùng — "task không tồn tại" và "task của workspace
     * khác" phải trả cùng một mã lỗi (TASK_NOT_FOUND), không phải REVIEW_ACCESS_DENIED.
     */
    @Override
    @Transactional(readOnly = true)
    public TaskReviewAssetResponse getReviewAssetForTask(String userId, String taskId, String assetId) {
        var context = taskAccessGuard.loadTaskForCaller(userId, taskId, WorkspaceRole.MEMBER);
        // Start gate (V107): the task's latest cut is its content — 403 / 1550 for the assigned editor before Start.
        startGate.requireOpen(context, userId);

        // Version tạo gần nhất trên mọi asset của task, không theo asset mới nhất — lý do ở javadoc findLatestLiveForTask.
        // VX-OUTPUTS-001: assetId (tùy chọn) thu phạm vi về ĐÚNG một output của task — mở "Opening clip A" phải ra chính nó,
        // không phải bản upload sau cùng của cả task. assetId thuộc task khác ⇒ không khớp ⇒ null, như task chưa nộp gì.
        Optional<ReviewVersion> latest = (assetId == null || assetId.isBlank()
                ? versionRepository.findLatestLiveForTask(context.task().getWorkspaceId(), taskId, Limit.of(1))
                : versionRepository.findLatestLiveForTaskAsset(
                        context.task().getWorkspaceId(), taskId, assetId, Limit.of(1)))
                .stream().findFirst();
        if (latest.isEmpty()) {
            return null;
        }
        ReviewVersion version = latest.get();
        ReviewAsset asset = assetRepository.findById(version.getAssetId()).orElse(null);
        if (asset == null) {
            return null;
        }
        String headVersionId = asset.getCurrentVersionId();

        return TaskReviewAssetResponse.builder()
                .assetId(asset.getId())
                .versionId(version.getId())
                .versionNumber(version.getVersionNumber())
                .fileName(version.getFileName())
                .mediaKind(version.getMediaKind())
                .sizeBytes(version.getSizeBytes())
                .durationMs(version.getDurationMs())
                .pipelineStatus(version.getPipelineStatus())
                .reviewState(version.getReviewState())
                .errorMessage(version.getErrorMessage())
                .createdAt(asset.getCreatedAt())
                .statusId(asset.getStatusId())
                .rowVersion(asset.getRowVersion())
                .headVersionId(headVersionId)
                .headVersionNumber(headVersionId == null ? null
                        : headVersionId.equals(version.getId()) ? version.getVersionNumber()
                        : versionRepository.findVersionNumber(headVersionId))
                .callerCanSendToClient(reviewSendPolicy.maySendToClient(userId, context.isAdmin(), context.task()))
                .reopensAt(clientFeedbackReopenService.reopensAt(List.of(taskId)).get(taskId))
                .build();
    }

    /**
     * Nạp phiên + version và kiểm quyền trong một bước.
     *
     * <p>{@code UploadSession} không có cột {@code workspaceId}, nên quyền phải suy ra từ
     * {@code ReviewVersion} của nó — không bao giờ từ tham số người gọi đưa lên. "Phiên không tồn
     * tại" và "phiên của workspace khác" trả về CÙNG một lỗi.
     */
    private Loaded loadForCaller(String userId, String uploadSessionId) {
        UploadSession session = uploadSessionRepository.findById(uploadSessionId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_UPLOAD_SESSION_NOT_FOUND));
        ReviewVersion version = versionRepository.findById(session.getVersionId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_UPLOAD_SESSION_NOT_FOUND));
        // AF C5 (N45 (3)): complete/abort/poll chỉ người up hoặc workspace ADMIN — xem ReviewAccessGuard.requireOwnSessionAccess.
        accessGuard.requireOwnSessionAccess(userId, version.getWorkspaceId(), version.getUploaderId());
        return new Loaded(session, version);
    }

    private record Loaded(UploadSession session, ReviewVersion version) {}

    /** AF C1 — loại media + mime sẽ lưu (ảnh: dạng chuẩn của allowlist). */
    private record ResolvedMedia(ReviewMediaKind kind, String mimeType) {}

    private record AssetTarget(ReviewAsset asset, boolean isNewAsset) {}
}
