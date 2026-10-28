package xyz.hustlytasker.task.service;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;

// F05 Giai đoạn C/D/E — tách riêng khỏi TaskService (F04) dù cùng module `task`: đúng A1 (5 endpoint
// chia theo bảng sở hữu, marketplace ghi vào Task nên nằm ở module task) nhưng là 1 luồng nghiệp vụ
// độc lập (phiên chợ) với vòng đời chính của Task, tách interface để không phình TaskService thêm 3
// method không liên quan tới B1-E3 của F04.
public interface TaskMarketplaceService {

    // C1: marketplaceOpen=false trả danh sách RỖNG (không phải lỗi) — verifyAccess/workspace-ACTIVE
    // vẫn áp dụng như mọi endpoint workspace-scoped khác.
    Page<TaskListItemResponse> getMarketplaceTasks(String callerUserId, String workspaceId, Pageable pageable);

    // D1: A4 — version bắt buộc, CAS thủ công. marketplaceOpen (note 1, check TRONG transaction) áp dụng trước khi chạm
    // tới CAS. Round A2 (Q6): không còn guard Rank D (A8).
    TaskResponse claimTask(String callerUserId, String taskId, Integer expectedVersion);

    // E1: chỉ chính assignee hiện tại, chỉ task claimSource=MARKET (A5), trong cửa sổ 10 phút kể từ
    // claimedAt (A9 — đồng hồ tiêm được qua Clock bean).
    TaskResponse returnTask(String callerUserId, String taskId, Integer expectedVersion);
}
