package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.dto.request.CreateShareLinkRequest;
import xyz.hustlytasker.review.dto.request.ShareLinkStateFilter;
import xyz.hustlytasker.review.dto.request.UpdateShareLinkRequest;
import xyz.hustlytasker.review.dto.response.ShareLinkListResponse;
import xyz.hustlytasker.review.dto.response.ShareLinkResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.entity.ShareLinkItem;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.repository.ShareLinkUnlockRepository;
import xyz.hustlytasker.review.service.SharesService;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.review.util.ReviewShareCursor;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * RV C5 "Copy link khách" và RV F (CRUD link cho nhân viên — xem javadoc interface về quyền và về việc không có xoá cứng).
 *
 * <p>Spec v2 §9.4 (W3-A): the task's client link ({@link #PRIMARY_SHARE_NAME}) is created only by the send itself —
 * {@code ClientSendChain}, under the advisory lock {@link #LOCK_KEY_PREFIX} — in the send's own transaction. The F07
 * after-commit {@code getOrCreatePrimaryShareForAsset} (REQUIRES_NEW) is gone with the bridge that called it.
 */
@Service
@RequiredArgsConstructor
public class SharesServiceImpl implements SharesService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** The advisory lock of a task's client link — taken by every send ({@code ClientSendChain}) before it reads the link. */
    static final String LOCK_KEY_PREFIX = "review:share:";
    static final String PRIMARY_SHARE_NAME = "CLIENT_BOARD";
    /** F15 — cùng tên tính năng mà {@code ShareLinkAdminServiceImpl} gate cho mật khẩu link portal. */
    static final String PASSWORD_FEATURE = "SHARE_LINK_PROTECTION";
    static final int PASSWORD_MIN = 4;
    static final int PASSWORD_MAX = 72;
    static final int DEFAULT_PAGE_SIZE = 50;
    static final int MAX_PAGE_SIZE = 200;

    private final ShareLinkRepository shareLinkRepository;
    private final ShareLinkItemRepository shareLinkItemRepository;
    private final ShareLinkUnlockRepository shareLinkUnlockRepository;
    private final ReviewAssetRepository assetRepository;
    private final TaskRepository taskRepository;
    private final xyz.hustlytasker.client.repository.ClientRepository clientRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ReviewAccessGuard accessGuard;
    private final ReviewSendPolicy reviewSendPolicy;
    private final EntitlementsService entitlementsService;
    private final PasswordEncoder passwordEncoder;
    private final ReviewProperties reviewProperties;
    private final Clock clock;
    private final xyz.hustlytasker.review.util.EditorFileScope editorFileScope;

    /**
     * Thứ tự guard của {@code TaskSyncServiceImpl.loadAssetTaskContext}: asset sống + thành viên (một mã cho cả hai) →
     * asset có task → task chưa lưu trữ → workspace ACTIVE + khoá ghi theo gói (giữ nguyên cổng của đường ghi cũ: link
     * khách là cửa vào của khách, kể cả khi chỉ đọc).
     *
     * <p>Spec v2 R5 / §9.4 (W3-A): read-only — see the interface. Before W3-A an admin's copy minted a live link for a task
     * still in internal review (the client then saw a cut nobody sent), or put another, unapproved output on the live one.
     */
    @Override
    @Transactional
    public ShareLinkResponse getOrCreateClientBoardForAsset(String callerUserId, String assetId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireAssetAccess(callerUserId, asset);
        if (asset.getTaskId() == null) {
            throw new AppException(ErrorCode.REVIEW_ASSET_HAS_NO_TASK);
        }
        Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), asset.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ASSET_HAS_NO_TASK));
        if (Boolean.TRUE.equals(task.getIsArchived())) {
            throw new AppException(ErrorCode.REVIEW_TASK_ARCHIVED);
        }
        Workspace workspace = accessGuard.requireActiveWorkspace(asset.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        // VX-R01: the link IS the client's access, so it follows the team's send permissions — otherwise an editor
        // stopped at internal review could hand the client the link themselves.
        boolean admin = isAdmin(callerUserId, asset.getWorkspaceId());
        reviewSendPolicy.requireMayRevealClientLink(callerUserId, admin, task);

        // R5 / R6 / R11: copying only SHOWS the link the client already holds, with this cut on it, while the task is with
        // the client (or completed after it). Minting one — for a task never sent, or after V7 revoked the last — or adding
        // this cut to it would put a cut nobody approved in front of the client: that is Approve & send's job (§9.4), with
        // its A5 move and its mark.
        boolean withTheClient = TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains(task.getStatus())
                || TaskStatusCatalog.COMPLETED.equals(task.getStatus());
        boolean maySend = reviewSendPolicy.maySendToClient(callerUserId, admin, task);
        if (withTheClient) {
            // Only a link the client can open: an expired one is as gone as a revoked one (the /r/ gate, the send chain
            // and ClientLinkLookup all read it so) — copying it hands staff a dead door.
            LocalDateTime now = LocalDateTime.now(clock);
            List<ShareLink> live = liveClientLinks(task).stream().filter(link -> !expired(link, now)).toList();
            if (live.isEmpty()) {
                // N112: a task sent on the old system holds its client link under another name.
                live = shareLinkRepository.findByWorkspaceIdAndTaskIdAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(
                        task.getWorkspaceId(), task.getId()).stream().filter(link -> !expired(link, now)).toList();
            }
            if (live.isEmpty()) {
                // With the client, but its link died (expired, or revoked by hand): "send first" would be wrong — it was
                // sent. Say what happened; re-sending replaces the link.
                throw new AppException(maySend ? ErrorCode.REVIEW_CLIENT_LINK_GONE : ErrorCode.REVIEW_CLIENT_LINK_NOT_ALLOWED);
            }
            ShareLink carrying = live.stream()
                    .filter(link -> shareLinkItemRepository.existsByShareLinkIdAndAssetId(link.getId(), assetId))
                    .findFirst().orElse(null);
            if (carrying != null) {
                return ShareLinkResponse.fromEntity(carrying, reviewProperties.getClientPortalBaseUrl());
            }
        }
        // Who may send is told what to do; anyone else, as before, that it is not theirs to hand out.
        throw new AppException(maySend ? ErrorCode.REVIEW_CLIENT_LINK_SEND_FIRST : ErrorCode.REVIEW_CLIENT_LINK_NOT_ALLOWED);
    }

    /**
     * The task's client link — the one Approve &amp; send creates ({@code taskId} set, {@link #PRIMARY_SHARE_NAME}). A
     * staff-made link (Storage page) has no task, so it is never "the client" (T2, §7.2 step 6).
     */
    static boolean isTaskClientLink(ShareLink share) {
        return share != null && share.getTaskId() != null && PRIMARY_SHARE_NAME.equals(share.getName());
    }

    /** Past its {@code expiresAt} — the {@code /r/} gate's reading ({@code GuestShareGateServiceImpl}). */
    static boolean expired(ShareLink share, LocalDateTime now) {
        return share.getExpiresAt() != null && share.getExpiresAt().isBefore(now);
    }

    /** The task's non-revoked client links, newest first — more than one only where an old row was revived by hand. */
    private List<ShareLink> liveClientLinks(Task task) {
        return shareLinkRepository.findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(
                task.getWorkspaceId(), task.getId(), PRIMARY_SHARE_NAME);
    }

    // ================================================================================ RV F — CRUD cho nhân viên

    /**
     * F1. Cổng billing đứng TRƯỚC khi tra asset (mọi cổng gói "ở đầu đường ghi" — F17 E), rồi mới tới thứ người dùng gửi.
     * {@code taskId} để null: ERD "null = tạo từ Team"; link CLIENT_BOARD của task chỉ có một đường tạo là approve-send / C5.
     */
    @Override
    @Transactional
    public ShareLinkResponse createShareLink(String callerUserId, CreateShareLinkRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(callerUserId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        // Editor scope: share links and the explorer trash belong to the Storage page, which editors only read.
        editorFileScope.requireWriter(callerUserId, workspace.getId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        LocalDateTime now = LocalDateTime.now(clock);

        String passwordHash = null;
        if (request.getPassword() != null && !request.getPassword().isBlank()) {
            entitlementsService.requireFeature(workspace.getProfileId(), PASSWORD_FEATURE);
            passwordHash = passwordEncoder.encode(normalizePassword(request.getPassword()));
        }
        requireFutureOrNull(request.getExpiresAt(), now);

        List<String> assetIds = new ArrayList<>(new LinkedHashSet<>(request.getAssetIds()));
        Map<String, ReviewAsset> assets = assetRepository.findByWorkspaceIdAndIdIn(workspace.getId(), assetIds).stream()
                .filter(a -> a.getDeletedAt() == null)
                .collect(Collectors.toMap(ReviewAsset::getId, Function.identity()));
        if (assets.size() != assetIds.size()) {
            // Một mã cho "không có", "của workspace khác" và "trong thùng rác": caller chưa chứng minh gì về id đó.
            throw new AppException(ErrorCode.REVIEW_SHARE_NOT_FOUND);
        }

        requireMayShareAll(callerUserId, workspace.getId(), assets.values());

        ShareLink share = shareLinkRepository.save(ShareLink.builder()
                .slug(UUID.randomUUID().toString())
                .workspaceId(workspace.getId())
                .name(blankToNull(request.getName()))
                .allowComments(orDefault(request.getAllowComments(), true))
                .allowDownload(orDefault(request.getAllowDownload(), false))
                .downloadOnlyWhenApproved(orDefault(request.getDownloadOnlyWhenApproved(), true))
                .showAllVersions(orDefault(request.getShowAllVersions(), false))
                .passwordHash(passwordHash)
                .expiresAt(request.getExpiresAt())
                .createdById(callerUserId)
                .build());
        List<ShareLinkResponse.Item> items = new ArrayList<>(assetIds.size());
        for (int i = 0; i < assetIds.size(); i++) {
            String assetId = assetIds.get(i);
            // ShareLinkItem không kế thừa BaseEntity nên createdAt đặt tay (xem javadoc entity).
            shareLinkItemRepository.save(ShareLinkItem.builder()
                    .shareLinkId(share.getId()).assetId(assetId).sortIndex(i).createdAt(now).build());
            items.add(ShareLinkResponse.Item.builder().assetId(assetId).name(assets.get(assetId).getName()).sortIndex(i).build());
        }

        AUDIT_LOG.info("event=REVIEW_SHARE_CREATED userId={} workspaceId={} shareId={} items={} password={} expiresAt={}",
                callerUserId, workspace.getId(), share.getId(), assetIds.size(), passwordHash != null, request.getExpiresAt());
        return ShareLinkResponse.fromEntity(share, reviewProperties.getClientPortalBaseUrl(), items);
    }

    /** VX-R08 — the brand behind this link, through its task; a staff-made link has no task and no brand to ask. */
    private boolean brandRequiresPassword(ShareLink share) {
        if (share.getTaskId() == null) {
            return false;
        }
        Integer clientId = taskRepository.findById(share.getTaskId()).map(Task::getClientId).orElse(null);
        return clientId != null && clientRepository.findById(clientId)
                .map(c -> Boolean.TRUE.equals(c.getRequireLinkPassword()))
                .orElse(false);
    }

    /** Whether the caller administers this workspace (OWNER/ADMIN) — membership itself is already checked. */
    private boolean isAdmin(String callerUserId, String workspaceId) {
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(WorkspaceMember::getRole)
                .map(TaskAccessGuard::isAdmin)
                .orElse(false);
    }

    /**
     * VX-R01 — a link puts work in front of the client, so every asset that belongs to a task follows that task's send
     * permissions. Media with no task behind it (workspace files) isn't a deliverable under review and isn't gated here.
     */
    private void requireMayShareAll(String callerUserId, String workspaceId, Collection<ReviewAsset> assets) {
        boolean admin = isAdmin(callerUserId, workspaceId);
        if (admin) {
            return;
        }
        for (ReviewAsset asset : assets) {
            if (asset.getTaskId() == null) {
                continue;
            }
            Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), workspaceId)
                    .orElseThrow(() -> new AppException(ErrorCode.REVIEW_SHARE_NOT_FOUND));
            reviewSendPolicy.requireMayRevealClientLink(callerUserId, false, task);
        }
    }

    /** F2. Đường ĐỌC: chỉ kiểm tư cách thành viên, không đòi ACTIVE — cùng ranh giới {@code listTrash}. */
    @Override
    @Transactional(readOnly = true)
    public ShareLinkListResponse listShareLinks(String callerUserId, String workspaceId, ShareLinkStateFilter state,
                                                String assetId, String cursor, int limit) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        // Editor scope: share links and the explorer trash belong to the Storage page, which editors only read.
        editorFileScope.requireWriter(callerUserId, workspaceId);
        ShareLinkStateFilter effectiveState = state == null ? ShareLinkStateFilter.ALL : state;
        int pageSize = limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);

        LocalDateTime now = LocalDateTime.now(clock);
        // Giá trị giữ chỗ khi cờ tắt — câu query không được nhận null (xem javadoc findPageForWorkspace).
        boolean afterCursor = cursor != null && !cursor.isBlank();
        LocalDateTime cursorCreatedAt = now;
        String cursorId = "";
        if (afterCursor) {
            ReviewShareCursor.Position at = ReviewShareCursor.decode(cursor);
            cursorCreatedAt = at.createdAt();
            cursorId = at.id();
        }
        String assetFilter = blankToNull(assetId);
        boolean all = effectiveState == ShareLinkStateFilter.ALL;
        List<ShareLink> rows = shareLinkRepository.findPageForWorkspace(
                workspaceId,
                all || effectiveState == ShareLinkStateFilter.LIVE,
                all || effectiveState == ShareLinkStateFilter.REVOKED,
                all || effectiveState == ShareLinkStateFilter.EXPIRED,
                now,
                assetFilter != null,
                assetFilter == null ? "" : assetFilter,
                afterCursor,
                cursorCreatedAt,
                cursorId,
                Limit.of(pageSize + 1));

        boolean hasMore = rows.size() > pageSize;
        List<ShareLink> page = hasMore ? rows.subList(0, pageSize) : rows;
        String baseUrl = reviewProperties.getClientPortalBaseUrl();
        List<ShareLinkResponse> items = page.stream().map(s -> ShareLinkResponse.fromEntity(s, baseUrl)).toList();
        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            ShareLink last = page.get(page.size() - 1);
            nextCursor = ReviewShareCursor.encode(last.getCreatedAt(), last.getId());
        }
        return ShareLinkListResponse.builder().items(items).nextCursor(nextCursor).build();
    }

    @Override
    @Transactional(readOnly = true)
    public ShareLinkResponse getShareLink(String callerUserId, String shareId) {
        ShareLink share = loadForRead(callerUserId, shareId);
        return ShareLinkResponse.fromEntity(share, reviewProperties.getClientPortalBaseUrl(), itemsOf(share));
    }

    /**
     * F4. Một câu UPDATE với điều kiện {@code rowVersion} = bản client đưa lên (nếu có) hoặc bản vừa nạp — 0 dòng ⇒ 1310.
     * Cổng billing và băm mật khẩu chạy trước câu CAS; một PATCH thua CAS chỉ tốn một lần băm, không ghi gì.
     */
    @Override
    @Transactional
    public ShareLinkResponse updateShareLink(String callerUserId, String shareId, UpdateShareLinkRequest request) {
        WriteContext ctx = loadForWrite(callerUserId, shareId);
        ShareLink share = ctx.share();
        // Một cơ chế duy nhất cho 1310 (khuôn casSetStatus của C3): điều kiện rowVersion nằm TRONG câu UPDATE — bản client đưa
        // lên nếu có, không thì bản vừa nạp. Không kiểm sớm ở đây: phá thử F7 chứng minh chính câu CAS chịu tải, không phải một
        // if trước nó.
        int expectedRowVersion = request.getExpectedRowVersion() != null ? request.getExpectedRowVersion() : share.getRowVersion();
        LocalDateTime now = LocalDateTime.now(clock);
        if (share.getTaskId() != null && request.getName() != null
                && !java.util.Objects.equals(blankToNull(request.getName()), share.getName())) {
            // §9.4: the task's client link is found by its name too (the send chain, Copy link, T2, the A6/A7 move guard) —
            // renamed, it would keep serving the client while the next send minted a second live link beside it.
            throw new AppException(ErrorCode.REVIEW_CLIENT_LINK_TASK_BOUND);
        }

        String passwordHash = share.getPasswordHash();
        boolean passwordChanged = false;
        if (request.getPassword() != null) {
            if (request.getPassword().isBlank()) {
                // VX-R08 — a brand that requires a password keeps it: clearing would leave a link its own gate shuts.
                if (passwordHash != null && brandRequiresPassword(share)) {
                    throw new AppException(ErrorCode.CLIENT_REQUIRES_LINK_PASSWORD);
                }
                passwordChanged = passwordHash != null;
                passwordHash = null;
            } else {
                entitlementsService.requireFeature(ctx.workspace().getProfileId(), PASSWORD_FEATURE);
                passwordHash = passwordEncoder.encode(normalizePassword(request.getPassword()));
                passwordChanged = true;
            }
        }

        LocalDateTime expiresAt = share.getExpiresAt();
        if (Boolean.TRUE.equals(request.getClearExpiresAt())) {
            expiresAt = null;
        } else if (request.getExpiresAt() != null) {
            requireFutureOrNull(request.getExpiresAt(), now);
            expiresAt = request.getExpiresAt();
        }

        int updated = shareLinkRepository.casUpdateSettings(
                share.getId(),
                expectedRowVersion,
                request.getName() != null ? blankToNull(request.getName()) : share.getName(),
                request.getAllowComments() != null ? request.getAllowComments() : share.isAllowComments(),
                request.getAllowDownload() != null ? request.getAllowDownload() : share.isAllowDownload(),
                request.getDownloadOnlyWhenApproved() != null ? request.getDownloadOnlyWhenApproved() : share.isDownloadOnlyWhenApproved(),
                request.getShowAllVersions() != null ? request.getShowAllVersions() : share.isShowAllVersions(),
                passwordHash,
                expiresAt,
                now);
        if (updated == 0) {
            throw new AppException(ErrorCode.REVIEW_SHARE_ROW_VERSION_MISMATCH);
        }
        if (passwordChanged) {
            // RV-9: bằng chứng "đã mở khoá" gắn với mật khẩu cũ — đổi/gỡ là chết hết, khách nhập lại.
            int unlocksDropped = shareLinkUnlockRepository.deleteByShareLinkId(share.getId());
            AUDIT_LOG.info("event=REVIEW_SHARE_PASSWORD_{} userId={} workspaceId={} shareId={} unlocksDropped={}",
                    passwordHash == null ? "CLEARED" : "SET", callerUserId, share.getWorkspaceId(), share.getId(), unlocksDropped);
        }
        AUDIT_LOG.info("event=REVIEW_SHARE_UPDATED userId={} workspaceId={} shareId={}",
                callerUserId, share.getWorkspaceId(), share.getId());
        return reload(share.getId());
    }

    @Override
    @Transactional
    public ShareLinkResponse setShareRevoked(String callerUserId, String shareId, boolean revoked) {
        WriteContext ctx = loadForWrite(callerUserId, shareId);
        ShareLink share = ctx.share();
        boolean currentlyRevoked = share.getRevokedAt() != null;
        if (currentlyRevoked == revoked) {
            // Đã đúng trạng thái: không đổi gì, không bump rowVersion — cùng bất biến C3/F08 "không đổi thì không ghi".
            return ShareLinkResponse.fromEntity(share, reviewProperties.getClientPortalBaseUrl(), itemsOf(share));
        }
        if (!revoked && share.getTaskId() != null) {
            // R5 / V7: a task's client link comes back only through Approve & send (a new link under the send's lock, the
            // A5 move, the mark). Un-revoked, the old slug would serve whatever the head is now — a send without the §9.4
            // chain — and beside a link a later send created it is a second live one (every send of the task then fails).
            throw new AppException(ErrorCode.REVIEW_CLIENT_LINK_TASK_BOUND);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        shareLinkRepository.setRevoked(share.getId(), revoked ? now : null, now);
        AUDIT_LOG.info("event=REVIEW_SHARE_{} userId={} workspaceId={} shareId={}",
                revoked ? "REVOKED" : "UNREVOKED", callerUserId, share.getWorkspaceId(), share.getId());
        return reload(share.getId());
    }

    // ================================================================================ Chung

    private record WriteContext(ShareLink share, Workspace workspace) {
    }

    /** Đọc: không có / workspace khác / không phải thành viên ⇒ đúng một mã, kiểm quyền TRƯỚC khi lộ gì. */
    private ShareLink loadForRead(String callerUserId, String shareId) {
        ShareLink share = shareLinkRepository.findById(shareId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_SHARE_NOT_FOUND));
        try {
            workspaceAccessService.verifyAccess(callerUserId, share.getWorkspaceId(), WorkspaceRole.MEMBER);
        } catch (AppException e) {
            throw new AppException(ErrorCode.REVIEW_SHARE_NOT_FOUND);
        }
        // Editor scope: share links and the explorer trash belong to the Storage page, which editors only read.
        if (!editorFileScope.isAdmin(callerUserId, share.getWorkspaceId())) {
            throw new AppException(ErrorCode.REVIEW_SHARE_NOT_FOUND);
        }
        return share;
    }

    /**
     * Ghi: thành viên (1308 nếu không) → admin (1309) → workspace ACTIVE → khoá ghi theo gói. Thứ tự IDOR trước, quyền
     * sau, trạng thái workspace cuối — cùng thứ tự {@code ReviewCommentServiceImpl.loadCommentForWrite}.
     *
     * <p>Admin only, like reading (editor scope: links belong to the Storage page). It used to be "the creator or an
     * admin": an editor becomes the creator of the task's client link through approve-send (extended permissions) or
     * Copy client link, and could then un-revoke a link V7 or an admin had killed — the client's old slug serving a new,
     * unapproved head with the task in A2 and no mark (R5: no switch, and no person below admin, turns V7 off).
     */
    private WriteContext loadForWrite(String callerUserId, String shareId) {
        ShareLink share = shareLinkRepository.findById(shareId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_SHARE_NOT_FOUND));
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, share.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_SHARE_NOT_FOUND));
        if (!TaskAccessGuard.isAdmin(member.getRole())) {
            throw new AppException(ErrorCode.REVIEW_SHARE_FORBIDDEN);
        }
        Workspace workspace = accessGuard.requireActiveWorkspace(share.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        return new WriteContext(share, workspace);
    }

    private List<ShareLinkResponse.Item> itemsOf(ShareLink share) {
        List<ShareLinkItem> rows = shareLinkItemRepository.findByShareLinkIdOrderBySortIndexAscAssetIdAsc(share.getId());
        List<String> assetIds = rows.stream().map(ShareLinkItem::getAssetId).filter(id -> id != null).toList();
        Map<String, String> names = assetIds.isEmpty() ? Map.of()
                : assetRepository.findByWorkspaceIdAndIdIn(share.getWorkspaceId(), assetIds).stream()
                        .collect(Collectors.toMap(ReviewAsset::getId, ReviewAsset::getName));
        return rows.stream()
                .filter(r -> r.getAssetId() != null)
                .map(r -> ShareLinkResponse.Item.builder()
                        .assetId(r.getAssetId()).name(names.get(r.getAssetId())).sortIndex(r.getSortIndex()).build())
                .toList();
    }

    private ShareLinkResponse reload(String shareId) {
        ShareLink after = shareLinkRepository.findById(shareId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_SHARE_NOT_FOUND));
        return ShareLinkResponse.fromEntity(after, reviewProperties.getClientPortalBaseUrl(), itemsOf(after));
    }

    /** D-RV-8: trim TRƯỚC khi đo và băm — cùng biên 4–72 với mật khẩu tài khoản; băm bằng đúng bean gate khách kiểm. */
    private static String normalizePassword(String raw) {
        String trimmed = raw.trim();
        if (trimmed.length() < PASSWORD_MIN || trimmed.length() > PASSWORD_MAX) {
            throw new AppException(ErrorCode.REVIEW_SHARE_PASSWORD_INVALID);
        }
        return trimmed;
    }

    private static void requireFutureOrNull(LocalDateTime expiresAt, LocalDateTime now) {
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new AppException(ErrorCode.REVIEW_SHARE_EXPIRES_IN_PAST);
        }
    }

    private static boolean orDefault(Boolean value, boolean fallback) {
        return value == null ? fallback : value;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
