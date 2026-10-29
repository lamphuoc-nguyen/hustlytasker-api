package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.response.ClientShareLinkResponse;

import java.util.List;

/**
 * F15 Giai đoạn C — {@code ShareLinkActions} (class diagram). Giữ đúng ranh giới D1 đã vẽ: method ở đây
 * chạy {@code gateShareLinkAdmin} (msg#22/#34 — {@code getSession + isSessionLive + canManageShareLinks})
 * RỒI MỚI giao phần còn lại cho {@code portal.sharelink.ClientShareLinkAdminService} (D1, {@code portal} sở
 * hữu bảng {@code ClientShareLink}).
 *
 * <p><b>D4 chốt qua {@code AskUserQuestion} (2026-09-01, checklist §1 D4)</b>: {@code isSessionLive} KHÔNG
 * cần code mới — {@code JwtAuthenticationFilter} đã tự chặn một tài khoản {@code LOCKED} hoặc một session
 * đã đổi version trên MỖI request (kiểm {@code isAccountNonLocked()} + so khớp {@code sessionVersion} trước
 * khi set {@code Authentication}), nên một {@code callerUserId} chạm tới được method ở đây nghĩa là session
 * của nó ĐÃ ĐANG sống. "Gate" thật sự chỉ còn một bước: {@code canManageShareLinks}. msg#24's thông báo
 * "Phiên đăng nhập đã hết hiệu lực" vì thế không có mã lỗi riêng (Giai đoạn B đã cố ý không mint) — nhánh đó
 * không tới được từ phía sau filter chain.
 */
public interface ShareLinkAdminService {

    /**
     * msg#21/#26-31 — tạo link mới cho {@code clientId}, sau khi qua {@code gateShareLinkAdmin}. N82: lời gọi tới bản 4 tham số
     * là self-call, không qua proxy — transaction phải mở ngay ở đây, nếu không cổng trần khách portal ({@code MANDATORY}) ném lỗi.
     */
    @org.springframework.transaction.annotation.Transactional
    default ClientShareLinkResponse createClientShareLink(String callerUserId, String workspaceId, Integer clientId) {
        return createClientShareLink(callerUserId, workspaceId, clientId, null);
    }

    /**
     * VX-D28 — with a role and expiry ({@code null} request = Approver, no expiry, as before). With a guest email the
     * link is that guest's and is emailed to them with the project, role and expiry.
     */
    ClientShareLinkResponse createClientShareLink(String callerUserId, String workspaceId, Integer clientId,
                                                  xyz.hustlytasker.crm.dto.request.ShareLinkAccessRequest request);

    /** VX-D28 — change an active link's role and expiry (a guest's email stays as it was). */
    ClientShareLinkResponse updateClientShareLinkAccess(String callerUserId, String workspaceId, String linkId,
                                                        xyz.hustlytasker.crm.dto.request.ShareLinkAccessRequest request);

    /** msg#33/#36-41 — thu hồi hiệu lực ngay lập tức, sau khi qua {@code gateShareLinkAdmin}. */
    void revokeClientShareLink(String callerUserId, String workspaceId, String linkId);

    /**
     * H7 — đặt ({@code rawPassphrase} có giá trị) hoặc gỡ ({@code null}/rỗng) mật khẩu của một link,
     * sau khi qua {@code gateShareLinkAdmin}. Xem
     * {@code portal.sharelink.ClientShareLinkAdminService#setClientShareLinkPassphrase} về vì sao đặt
     * và gỡ dùng chung một đường, và về việc token mở khoá đã phát KHÔNG bị thu hồi theo.
     */
    void setClientShareLinkPassphrase(String callerUserId, String workspaceId, String linkId,
                                      String rawPassphrase);

    /** {@code listClientShareLinks} — liệt kê link của một client, sau khi qua {@code gateShareLinkAdmin}. */
    List<ClientShareLinkResponse> listClientShareLinks(String callerUserId, String workspaceId, Integer clientId);
}
