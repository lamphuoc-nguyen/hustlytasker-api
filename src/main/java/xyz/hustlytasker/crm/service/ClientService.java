package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.response.ClientResponse;

import java.util.List;

/**
 * F15 Giai đoạn C — {@code CrmActions} (class diagram). Chỉ 2 trong 11 method có sequence coverage
 * (checklist §1 D3): {@code getClients} (msg#1-8) và {@code createClient} (msg#9-19). Chín method còn lại
 * (updateClient/deleteClient/restoreClient/permanentlyDeleteClient/mergeClientIntoParent/unmergeClient/
 * getTrashedClients/getClientDetail/createProject) cố ý CHƯA có chữ ký ở đây — mỗi cái là một quyết định
 * ghi lại riêng khi thật sự được build (D3), không đoán trước hình dạng từ tên method.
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
}
