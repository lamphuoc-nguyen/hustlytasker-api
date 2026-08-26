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
            workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        } catch (AppException e) {
            throw new AppException(ErrorCode.REVIEW_UPLOAD_SESSION_NOT_FOUND);
        }
    }

    /** Đường vào theo versionId (phát vé xem). Cùng lý lẽ như trên, mã khác vì tài nguyên khác. */
    public void requireVersionAccess(String userId, String workspaceId) {
        try {
            workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        } catch (AppException e) {
            throw new AppException(ErrorCode.REVIEW_ACCESS_DENIED);
        }
    }
}
