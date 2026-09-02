package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.response.ClientDetailResponse;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.dto.response.ClientTrashResponse;

import java.util.List;

/**
 * F15 Giai đoạn C/G — {@code CrmActions} (class diagram). Giai đoạn G (checklist Giai đoạn F, D8-D11) thêm
 * 5 method từ D3 backlog: {@code deleteClient}/{@code restoreClient}/{@code permanentlyDeleteClient}/
 * {@code getTrashedClients}/{@code getClientDetail} — nay 7 trong 11 method có chữ ký. Bốn method còn lại
 * ({@code updateClient}/{@code mergeClientIntoParent}/{@code unmergeClient}/{@code createProject}) cố ý CHƯA
 * có chữ ký — zero diagram coverage VÀ state-changing, để lại cho một Giai đoạn có product ask rõ hơn.
 */
public interface ClientService {

    /**
     * msg#2-8 — {@code verifyFinanceAccess(workspaceId)} (cùng {@code WorkspaceAccessService.verifyAccess
     * (ADMIN)} mà {@code createClient} dùng qua tên khác, checklist §3 "guard mismatch" note) rồi
     * {@code client.findMany(parentId null, status ACTIVE, include subsidiaries)}. Trả về danh sách client
     * GỐC (không phải sub-client) của profile gắn với {@code workspaceId}, mỗi client kèm một cấp con.
     */
    List<ClientResponse> getClients(String callerUserId, String workspaceId);

    /**
     * msg#10-19 — khoá advisory theo {@code (profileId, normalizedName, parentId)} (D5), kiểm parent còn
     * ACTIVE (msg#16), chống trùng tên NFC-normalize + lowercase cùng cấp trong profile (msg#17), rồi giao
     * INSERT thật cho {@code client::service.ClientAdminService} (D1 — {@code client} sở hữu bảng).
     */
    ClientResponse createClient(String callerUserId, String workspaceId, CreateClientRequest request);

    /**
     * D8 — soft-delete ĐỆ QUY toàn bộ subtree (client + mọi con/cháu ACTIVE), một lượt ghi bulk. Idempotent:
     * gọi lại trên client đã SOFT_DELETED thì no-op.
     */
    void deleteClient(String callerUserId, String workspaceId, Integer clientId);

    /**
     * D9 — khôi phục MỘT hàng (không cascade con). Guard: phải SOFT_DELETED, còn trong cửa sổ
     * {@code hardDeleteAfter}, parent (nếu có) còn ACTIVE, không trùng tên cùng cấp (excludeId = chính nó) —
     * tái dùng khoá advisory D5.
     */
    void restoreClient(String callerUserId, String workspaceId, Integer clientId);

    /**
     * D10 — {@code DELETE} thật. Guard trước: phải SOFT_DELETED, không còn con status khác MERGED (D6). Guard
     * Invoice KHÔNG pre-check — bắt {@code DataIntegrityViolationException} từ chính DB RESTRICT, dịch sang
     * {@code CRM_CLIENT_HAS_INVOICE}.
     */
    void permanentlyDeleteClient(String callerUserId, String workspaceId, Integer clientId);

    /**
     * D11 — danh sách phẳng mọi client {@code SOFT_DELETED} của profile, mới nhất trước. Không cascade/cây.
     */
    List<ClientTrashResponse> getTrashedClients(String callerUserId, String workspaceId);

    /**
     * D11 — chi tiết một client (mọi status, không chỉ ACTIVE), gồm subsidiaries 1 cấp + Project list. Task
     * cố ý không nested (xem checklist Giai đoạn F D11).
     */
    ClientDetailResponse getClientDetail(String callerUserId, String workspaceId, Integer clientId);
}
