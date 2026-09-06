package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.response.ClientDetailResponse;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.dto.response.ClientTrashResponse;
import xyz.hustlytasker.crm.dto.response.RestoreClientResponse;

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
     * P6 Giai đoạn B (2026-09-04, {@code Q-P6-2}) — khôi phục <b>toàn bộ subtree SOFT_DELETED</b>, nghịch
     * đảo của {@link #deleteClient}. Trước đó là "MỘT hàng, không cascade con" (F15 D9); đổi vì diagram
     * <b>P6</b> vẽ {@code collectClientSubtreeIds(id, SOFT_DELETED)} + {@code updateMany} (msg#5, #8) trong
     * khi diagram F15 không vẽ chữ cascade nào cho restore — hai diagram mâu thuẫn, chủ dự án chốt theo P6
     * (finding {@code P6-4}).
     *
     * <p><b>Guard:</b> node gốc phải SOFT_DELETED và còn trong cửa sổ {@code hardDeleteAfter} (cửa sổ chỉ
     * xét node GỐC — đó là hàng người dùng bấm, và {@code Client} không có cron xoá cứng nào nên hạn này
     * là chính sách chứ không phải hạn chót thật); parent của gốc (nếu có) còn ACTIVE; và <b>từng node</b>
     * trong subtree không trùng tên cùng cấp — cả với client ACTIVE đang sống lẫn với node khác trong
     * chính subtree đó. Khoá advisory D5 lấy cho mọi cặp (tên, parentId) sắp thành ACTIVE, theo thứ tự cố
     * định.
     */
    RestoreClientResponse restoreClient(String callerUserId, String workspaceId, Integer clientId);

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
