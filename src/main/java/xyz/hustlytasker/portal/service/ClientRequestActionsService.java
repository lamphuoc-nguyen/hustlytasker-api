package xyz.hustlytasker.portal.service;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import xyz.hustlytasker.portal.dto.response.ClientRequestAcceptResponse;
import xyz.hustlytasker.portal.dto.response.ClientRequestDetailResponse;
import xyz.hustlytasker.portal.dto.response.ClientRequestSummaryResponse;

/**
 * F10 · Client request inbox — cụm 2 (msg#22-52), phía ADMIN xử lý những {@code ClientTaskRequest} do
 * F09 D1 ghi. Xem [`F10_CLIENT_REQUEST_INBOX_CHECKLIST.md`] cho toàn bộ quyết định A1-A6.
 *
 * <p>{@code markRequestAccepted}/{@code getUnreadRequestCount}'s tên trong class diagram xuất hiện ở đây
 * là {@link #unreadCount} — {@code markRequestAccepted} (A2) bị backlog, không có method tương ứng.
 */
public interface ClientRequestActionsService {

    Page<ClientRequestSummaryResponse> list(String callerUserId, String workspaceId, Pageable pageable);

    /** Một yêu cầu kèm đủ trường intake — cùng guard ADMIN và tra id+workspaceId+profileId như accept/reject. */
    ClientRequestDetailResponse get(String callerUserId, String workspaceId, String requestId);

    long unreadCount(String callerUserId, String workspaceId);

    ClientRequestAcceptResponse accept(String callerUserId, String workspaceId, String requestId);

    void reject(String callerUserId, String workspaceId, String requestId, String note);
}
