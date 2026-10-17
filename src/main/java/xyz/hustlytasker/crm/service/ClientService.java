package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.request.MoveClientRequest;
import xyz.hustlytasker.crm.dto.request.RenameClientRequest;
import xyz.hustlytasker.crm.dto.request.SetClientAcceptsRequestsRequest;
import xyz.hustlytasker.crm.dto.request.SetClientRequireLinkPasswordRequest;
import xyz.hustlytasker.crm.dto.request.SetClientBriefRequest;
import xyz.hustlytasker.crm.dto.response.ClientBriefResponse;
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
 *
 * <p><b>Drag-and-drop (2026-09-08, product ask ngoài F15 diagram)</b> — {@link #moveClient} và
 * {@link #reorderClients} thêm cho CRM list page: kéo-thả một sub-client sang một client gốc khác
 * (reparent), và kéo-thả sắp lại thứ tự các client gốc. Không nằm trong bốn method "cố ý chưa có chữ ký"
 * ở trên — {@code moveClient} không phải {@code updateClient} tổng quát (chỉ đổi đúng một trường,
 * {@code parentId}, không đổi tên/tier/rating), và {@code reorderClients} không đổi field nào diagram F15
 * từng nhắc tới ({@code sortOrder} là cột mới, thuần hiển thị).
 *
 * <p><b>Client rename (2026-09-09, product ask: sửa tên client ngay trong client detail sheet)</b> —
 * {@link #renameClient} thêm cùng lý do {@code moveClient} đã thêm: chỉ đổi đúng một trường
 * ({@code name}), không phải {@code updateClient} tổng quát (không đổi tier/rating/parentId/deposit).
 * Guard trùng tên dùng lại nguyên xi phép so tên của {@code createClient}/{@code moveClient} (khoá
 * advisory rồi NFC-normalize + lowercase, cùng cấp trong profile), chỉ khác việc so ở CÙNG một cấp
 * ({@code parentId} của client không đổi) thay vì ở cấp đích của một cú move.
 */
public interface ClientService {

    /**
     * msg#2-8 — {@code verifyFinanceAccess(workspaceId)} (cùng {@code WorkspaceAccessService.verifyAccess
     * (ADMIN)} mà {@code createClient} dùng qua tên khác, checklist §3 "guard mismatch" note) rồi
     * {@code client.findMany(parentId null, status ACTIVE, include subsidiaries)}. Trả về danh sách client
     * GỐC (không phải sub-client) của profile gắn với {@code workspaceId}, mỗi client kèm một cấp con.
     */
    List<ClientResponse> getClients(String callerUserId, String workspaceId);

    /** Profile directory for the Add existing picker. Workspace ADMIN and Profile ADMIN required. */
    List<ClientResponse> getAvailableClients(String callerUserId, String workspaceId);

    /** Adds this existing project/brand to the folder; no copy, contact invitation or task mutation. */
    ClientResponse includeClient(String callerUserId, String workspaceId, Integer clientId);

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

    /**
     * Reparents {@code clientId} under {@code request.parentId()}, or — when {@code parentId} is null —
     * promotes it to a root client itself (the CRM list's "make this the client" action on a sub-client).
     * A non-null destination must be an ACTIVE root client (parentId null) in the same profile —
     * reparenting under another sub-client, or reparenting/promoting a client that itself still has
     * children, would create a tree deeper than the one level {@code getClients}/{@code findPortalScope}
     * assume everywhere else, so both are rejected with {@code CRM_CLIENT_INVALID_MOVE_TARGET}. Same
     * duplicate-name guard as {@link #createClient} (D5), scoped to the destination level (root-level
     * siblings when promoting).
     */
    ClientResponse moveClient(String callerUserId, String workspaceId, Integer clientId, MoveClientRequest request);

    /**
     * Sets the on-screen order of the caller's root clients to exactly {@code orderedIds}. The list must
     * contain the same set of ids as the caller's current ACTIVE root clients — no more, no fewer — or the
     * call is rejected with {@code CRM_CLIENT_REORDER_MISMATCH} rather than silently applying a partial
     * reorder. Returns the roots in their new order (same shape as {@link #getClients}).
     */
    List<ClientResponse> reorderClients(String callerUserId, String workspaceId, List<Integer> orderedIds);

    /**
     * Drag-and-drop "drop a sub-client onto its own parent" — swaps the two: {@code clientId} (currently
     * a sub-client) becomes the root, and its former parent becomes {@code clientId}'s sub-client.
     *
     * <p>Only defined when the parent has <b>no other children</b> — {@code clientId} must be its ONLY
     * sub-client. Otherwise the parent's other children would become grandchildren of the promoted client
     * once the parent moves under it, a tree deeper than the one level {@code getClients}/
     * {@code findPortalScope} assume everywhere else; rejected with {@code CRM_CLIENT_INVALID_MOVE_TARGET},
     * same as {@link #moveClient}'s depth guards. Also rejected with that code if {@code clientId} is
     * already a root (nothing to swap with). Implemented as {@link #moveClient}'s two underlying writes
     * (promote the child, then reparent the former parent under it) inside one transaction — composing two
     * separate HTTP calls from the caller risks leaving the tree half-swapped if the second one failed.
     */
    ClientResponse swapWithParent(String callerUserId, String workspaceId, Integer clientId);

    /**
     * Renames {@code clientId} in place — {@code parentId}/{@code tier}/{@code inputQuality}/
     * {@code paymentRating}/{@code depositBalance} are untouched. Same duplicate-name guard as
     * {@link #createClient}/{@link #moveClient} (D5), scoped to the client's CURRENT level (its
     * {@code parentId} doesn't change here), excluding {@code clientId} itself from the comparison.
     */
    ClientResponse renameClient(String callerUserId, String workspaceId, Integer clientId,
                                 RenameClientRequest request);

    /**
     * Turns portal task requests on or off for {@code clientId} — every other field is untouched. Same
     * IDOR order, write entitlement and ACTIVE guard as {@link #renameClient}. While off, the portal's
     * submit endpoint rejects new requests for this client with {@code PORTAL_REQUESTS_DISABLED}; for a
     * root client that covers every sub-client brand under its links too.
     */
    /**
     * VX-R08 — turns this brand's "a client link needs a password" rule on or off. Same IDOR order, profile-admin rule,
     * ACTIVE guard and plan write lock as {@link #setAcceptsRequests}. While on, a link of this brand that has no
     * password set doesn't open for the client, and an existing password can't be cleared.
     */
    ClientResponse setRequireLinkPassword(String callerUserId, String workspaceId, Integer clientId,
                                          SetClientRequireLinkPasswordRequest request);

    ClientResponse setAcceptsRequests(String callerUserId, String workspaceId, Integer clientId,
                                      SetClientAcceptsRequestsRequest request);

    /**
     * VX-NAV-TIMELINE — sets (or, with both dates null, clears) a project's own period. Same guard and plan lock as
     * {@link #setClientGroup}; unlike it, this one applies to a campaign as much as to a brand.
     */
    ClientResponse setClientTimeline(String callerUserId, String workspaceId, Integer clientId,
                                     xyz.hustlytasker.crm.dto.request.SetClientTimelineRequest request);

    /**
     * V60 — sets (or, with {@code null}, clears) where a project stands on the Project Level View. Same guard and plan
     * lock as {@link #setClientTimeline}.
     */
    ClientResponse setClientStage(String callerUserId, String workspaceId, Integer clientId,
                                  xyz.hustlytasker.crm.dto.request.SetClientStageRequest request);

    /**
     * V57 — files a brand under a folder, or takes it out of one ({@code brandFolderId == null}). Same IDOR order,
     * write entitlement and ACTIVE guard as {@link #renameClient}. A campaign is rejected with
     * {@code CRM_CLIENT_GROUP_ROOT_ONLY} — it always shows under its brand.
     */
    ClientResponse setBrandFolder(String callerUserId, String workspaceId, Integer clientId,
                                  xyz.hustlytasker.crm.dto.request.SetBrandFolderRequest request);

    /** V57 — the agency's brand folders, in tree order. Same read gate as {@link #getClients}. */
    java.util.List<xyz.hustlytasker.crm.dto.response.BrandFolderResponse> getBrandFolders(
            String callerUserId, String workspaceId);

    xyz.hustlytasker.crm.dto.response.BrandFolderResponse createBrandFolder(
            String callerUserId, String workspaceId, xyz.hustlytasker.crm.dto.request.BrandFolderRequest request);

    xyz.hustlytasker.crm.dto.response.BrandFolderResponse renameBrandFolder(
            String callerUserId, String workspaceId, String folderId,
            xyz.hustlytasker.crm.dto.request.BrandFolderRequest request);

    /** Deletes the heading only; the brands under it return to the tree's top level. */
    void deleteBrandFolder(String callerUserId, String workspaceId, String folderId);

    /**
     * A project's brief IN THIS WORKSPACE (video review R3, owner answer Q1 = C: each workspace has its own copy; no row = no
     * brief, never the old shared one) with its revision. Read: a member who can see the project, or holds EDIT_BRIEF on it.
     */
    ClientBriefResponse getBrief(String callerUserId, String workspaceId, Integer clientId);

    /**
     * Replaces this workspace's brief ({@code null}/blank clears it). D1: Owner, or EDIT_BRIEF covering the project here (1103
     * otherwise); plan write lock; ACTIVE project. Compare-and-set on {@code baseRevision}: a stale save is refused with
     * {@link BriefRevisionConflictException} (1616) carrying the current brief, and writes nothing.
     */
    ClientBriefResponse setBrief(String callerUserId, String workspaceId, Integer clientId,
                                 SetClientBriefRequest request);
}
