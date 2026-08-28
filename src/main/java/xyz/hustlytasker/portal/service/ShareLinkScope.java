package xyz.hustlytasker.portal.service;

import java.util.Set;

/**
 * msg#6-7 — phạm vi mà MỘT token của client portal với tới được. Đây là object gác cửa của cả F09:
 * mọi cụm sau (duyệt/yêu cầu sửa, gửi request mới, tải hoá đơn) đều phải kiểm tài nguyên nằm trong
 * phạm vi này trước khi động vào, và mỗi action **tự resolve lại token từ đầu** (msg#16) chứ không
 * cache phạm vi giữa các request.
 *
 * <p>Vai trò tương đương {@code GuestShareVersionResolver} của F08: một chỗ duy nhất định nghĩa
 * "khách này được chạm vào cái gì", để luật không thể chặt ở đường này mà lỏng ở đường kia.
 *
 * @param shareLinkId    id của {@code ClientShareLink} đã resolve — dùng để đóng dấu
 *                       {@code viaShareLinkId} lên mọi hàng khách tạo ra.
 * @param rootClientId   client mà link được phát cho.
 * @param profileId      profile sở hữu link; mọi truy vấn về sau phải lọc kèm cột này.
 * @param clientIds      **root + các brand con của nó** — xem javadoc {@code resolveShareToken} về vì sao
 *                       tập này nhiều hơn một phần tử.
 * @param workspaceIds   các Workspace ACTIVE của {@code profileId} — "period" mà wizard cho khách chọn.
 * @param canApprove     {@code ClientShareLink.canApprove}; false ⇒ cụm 2 và 3 đóng.
 * @param allowDownload  cho phép tải tài liệu/zip (Giai đoạn E).
 * @param allowVideoComments cho phép bình luận trên video khi đi sang {@code /r/{slug}} của F08.
 * @param showAllVersions hiện mọi version hay chỉ bản mới nhất.
 */
public record ShareLinkScope(
        String shareLinkId,
        Integer rootClientId,
        String profileId,
        Set<Integer> clientIds,
        Set<String> workspaceIds,
        boolean canApprove,
        boolean allowDownload,
        boolean allowVideoComments,
        boolean showAllVersions
) {

    /** Tài nguyên gắn client này có nằm trong tầm với của token không. */
    public boolean coversClient(Integer clientId) {
        return clientId != null && clientIds.contains(clientId);
    }

    /** msg#39 "Invalid period" — workspaceId khách gửi lên phải thuộc profile của link. */
    public boolean coversWorkspace(String workspaceId) {
        return workspaceId != null && workspaceIds.contains(workspaceId);
    }
}
