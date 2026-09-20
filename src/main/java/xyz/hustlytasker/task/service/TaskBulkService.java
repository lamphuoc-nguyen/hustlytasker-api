package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.BulkTaskAssignRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskFolderRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskStatusRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskUpdateRequest;
import xyz.hustlytasker.task.dto.response.TaskBulkResultResponse;

/**
 * AF Giai đoạn F (OPEN_ITEMS N48 (3), D-AF-6 + D-AF-21…25) — thao tác hàng loạt trên task của MỘT workspace. Mỗi task đi đúng đường lẻ
 * của {@link TaskService} trong transaction riêng; kết quả từng dòng. Không có "xoá hàng loạt" riêng: huỷ = {@link #updateStatus} với
 * {@code "Đã huỷ"} (D-AF-21).
 */
public interface TaskBulkService {

    TaskBulkResultResponse updateStatus(String callerUserId, String workspaceId, BulkTaskStatusRequest request);

    TaskBulkResultResponse assign(String callerUserId, String workspaceId, BulkTaskAssignRequest request);

    TaskBulkResultResponse update(String callerUserId, String workspaceId, BulkTaskUpdateRequest request);

    /** Velox — file tasks into a project folder (or back to the top level); per-row results like the others. */
    TaskBulkResultResponse setFolder(String callerUserId, String workspaceId, BulkTaskFolderRequest request);
}
