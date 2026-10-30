package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

/**
 * Guard chung cho mọi endpoint của F06. Tái dùng {@code WorkspaceAccessService.verifyAccess} đã có
 * từ F02 thay vì viết lại — checklist §0 yêu cầu đúng điều đó.
 *
 * <p><b>Hai tầng, hai loại lỗi, và lý do chúng khác nhau:</b>
 * <ol>
 *   <li><b>Vào theo workspaceId</b> (initiate): {@code verifyAccess} trả cùng một
 *       {@code WORKSPACE_ACCESS_DENIED} cho "workspace không tồn tại" và "không phải thành viên" —
 *       phân biệt được là biến API thành máy dò workspaceId. Sau đó mới kiểm ACTIVE và trả
 *       {@code WORKSPACE_NOT_ACTIVE}: tới bước này caller đã chứng minh mình là thành viên, nên biết
 *       workspace đang ở thùng rác là thông tin nghiệp vụ hợp lệ, không phải rò rỉ (chuẩn F03-6).</li>
 *   <li><b>Vào theo id của tài nguyên review</b> (uploadSessionId / versionId): caller chưa chứng
 *       minh được gì cả, nên "không tồn tại" và "có thật nhưng của workspace khác" BẮT BUỘC trả về
 *       cùng một mã. Đó là lý do 2 method dưới ném đúng một loại lỗi cho cả hai trường hợp.</li>
 * </ol>
 *
 * <p><b>Vì sao guard ACTIVE phải nằm ở đây chứ không tin verifyAccess:</b> {@code verifyAccess} chỉ
 * đọc {@code WorkspaceMember}, không bao giờ load {@code Workspace} — nên workspace đã soft-delete
 * vẫn pass. Đúng lỗ hổng F04-8 và F05 B2 đã phải vá riêng ở hai chỗ khác nhau.
 */
@Component
@RequiredArgsConstructor
public class ReviewAccessGuard {

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;
    private final EditorFileScope editorFileScope;
    private final xyz.hustlytasker.review.repository.ReviewAssetRepository assetRepository;

    /**
     * {@link #requireVersionAccess} for one file: a member of its workspace who may also see it — an editor only the
     * files of their own tasks and projects. Someone else's file answers like a missing one (REVIEW_ACCESS_DENIED).
     */
    public void requireAssetAccess(String userId, xyz.hustlytasker.review.entity.ReviewAsset asset) {
        requireVersionAccess(userId, asset.getWorkspaceId());
        // Start gate (V107): a file of the caller's not-started task answers "press Start" (403 / 1550).
        editorFileScope.requireStarted(userId, asset.getWorkspaceId(), asset);
        if (!editorFileScope.canSee(userId, asset.getWorkspaceId(), asset)) {
            throw new AppException(ErrorCode.REVIEW_ACCESS_DENIED);
        }
    }

    /** {@link #requireAssetAccess} reached through one of the file's versions. */
    public void requireVersionAccess(String userId, xyz.hustlytasker.review.entity.ReviewVersion version) {
        requireVersionAccess(userId, version.getWorkspaceId());
        xyz.hustlytasker.review.entity.ReviewAsset asset = assetRepository.findById(version.getAssetId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        editorFileScope.requireStarted(userId, version.getWorkspaceId(), asset);
        if (!editorFileScope.canSee(userId, version.getWorkspaceId(), asset)) {
            throw new AppException(ErrorCode.REVIEW_ACCESS_DENIED);
        }
    }

    /** Đường vào theo workspaceId — dùng cho initiate. */
    public Workspace requireActiveWorkspaceAccess(String userId, String workspaceId, WorkspaceRole minRole) {
        workspaceAccessService.verifyAccess(userId, workspaceId, minRole);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }

    /**
     * Đường vào theo uploadSessionId. Không phải thành viên workspace của phiên ⇒ trả ĐÚNG cái lỗi mà
     * một id bịa ra sẽ nhận được.
     */
    public void requireSessionAccess(String userId, String workspaceId) {
        try {
            workspaceAccessService.verifyAccessIgnoringLock(userId, workspaceId, WorkspaceRole.MEMBER);
        } catch (AppException e) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_SESSION_NOT_FOUND);
        }
        assertStaffAccess(workspaceId);
    }

    /**
     * AF C5 (OPEN_ITEMS N45 (3)) — phiên upload thuộc về NGƯỜI up, không phải "mọi thành viên workspace": trước bản vá một MEMBER
     * complete/abort được upload của đồng nghiệp, và abort xoá object R2 ⇒ phá lượt upload đang chạy. Luồng hệ cũ
     * ({@code upload-service.ts:405/548/677/728}): người up hoặc workspace ADMIN, ở cả resume, complete, abort, poll.
     * {@code uploaderId} gán lúc initiate từ phiên đăng nhập và không đường nào ghi lại. Không phải người up cũng không phải
     * ADMIN ⇒ đúng mã che của {@link #requireSessionAccess} — phân biệt "không phải của bạn" với "không tồn tại" là lộ id thật.
     */
    public void requireOwnSessionAccess(String userId, String workspaceId, String uploaderId) {
        requireSessionAccess(userId, workspaceId);
        if (userId.equals(uploaderId)) {
            return;
        }
        try {
            workspaceAccessService.verifyAccessIgnoringLock(userId, workspaceId, WorkspaceRole.ADMIN);
        } catch (AppException e) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_SESSION_NOT_FOUND);
        }
    }

    /** Đường vào theo versionId (phát vé xem). Cùng lý lẽ như trên, mã khác vì tài nguyên khác. */
    public void requireVersionAccess(String userId, String workspaceId) {
        try {
            workspaceAccessService.verifyAccessIgnoringLock(userId, workspaceId, WorkspaceRole.MEMBER);
        } catch (AppException e) {
            throw new AppException(ErrorCode.REVIEW_ACCESS_DENIED);
        }
        assertStaffAccess(workspaceId);
    }

    /**
     * AF A3 (N44 (4), D-AF-4): hai method trên nuốt MỌI AppException của verifyAccess thành mã "không tồn tại" (che IDOR), nên
     * khoá LOCKED phải hỏi SAU vòng try — member thật nhận 1271, người ngoài vẫn nhận mã che. Cùng luật bỏ qua khi workspace không
     * có dòng như WorkspaceAccessServiceImpl.
     */
    private void assertStaffAccess(String workspaceId) {
        workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).ifPresent(entitlementsService::assertStaffAccessAllowed);
    }

    /**
     * <b>Workspace phải còn ACTIVE mới cho GHI</b> — thêm 2026-08-26 bởi bảng rule × path của F08 F6.
     *
     * <p>Lỗ đã tồn tại từ F06: {@link #requireActiveWorkspaceAccess} (initiate) kiểm ACTIVE, nhưng
     * {@link #requireSessionAccess} và {@link #requireVersionAccess} thì KHÔNG — và F07's
     * {@code loadAssetTaskContext} cũng không. Nghĩa là workspace đã nằm trong thùng rác vẫn
     * complete được upload, vẫn bình luận được, và — đắt nhất — vẫn bấm được "duyệt & gửi khách",
     * thứ gửi thư ra ngoài và lật status của Task. Không một test theo endpoint nào thấy được: xét
     * riêng thì từng endpoint đều đúng. Đây đúng là dạng lỗi mà bảng rule × path được lập ra để bắt,
     * và là lần thứ ba dự án gặp nó (F04-8, F05 B2 — xem javadoc {@code TaskAccessGuard}).
     *
     * <p><b>Chỉ áp cho đường GHI.</b> Đọc (danh sách comment, trạng thái upload, vé xem) vẫn chạy
     * bình thường trên workspace trong thùng rác: soft-delete là có thể khôi phục, và chặn cả đường
     * đọc chỉ làm người dùng mất khả năng xem lại thứ họ sắp khôi phục mà không ngăn được thiệt hại
     * nào. Cùng ranh giới mà {@code TaskAccessGuard.loadActiveWorkspace} đã vạch.
     *
     * <p>Trả {@code WORKSPACE_NOT_ACTIVE} chứ không giấu sau lỗi IDOR: tới được đây thì caller đã
     * chứng minh mình là thành viên rồi, nên "workspace đang ở thùng rác" là thông tin nghiệp vụ hợp
     * lệ — cùng lập luận đã ghi ở javadoc class.
     */
    public Workspace requireActiveWorkspace(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        // F17 F: trả về Workspace đã load để caller lấy profileId cho khoá ghi theo gói mà không tốn thêm query.
        return workspace;
    }
}
