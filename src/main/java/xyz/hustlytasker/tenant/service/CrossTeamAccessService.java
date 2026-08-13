package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.response.ProfileAccessRequestResponse;

import java.util.List;

public interface CrossTeamAccessService {

    /**
     * E1 — caller (đã là OWNER/ADMIN của ít nhất 1 Profile — team gốc "bảo lãnh") xin quyền vào
     * targetProfileId. Tự-phục-vụ: {@code userId == requestedById == callerId} — request DTO không
     * nhận userId riêng (xem ghi chú Giai đoạn E trong F03_MEMBERSHIP_INVITE_CHECKLIST.md). Update-
     * in-place nếu đã có dòng cũ ở trạng thái cuối (APPROVED/REJECTED) — unique constraint DB
     * (userId, targetProfileId) không có cột status nên không thể insert dòng mới cho cặp đã tồn tại.
     */
    ProfileAccessRequestResponse requestCrossTeamAccess(String callerId, String targetProfileId);

    /**
     * E2 — approver phải OWNER/ADMIN của targetProfileId (Profile đích, không phải Profile gốc của
     * người gửi request). requestId không tồn tại và approver không đủ quyền trên request tồn tại
     * thật đều trả cùng lỗi generic (IDOR-safe, xem G6).
     */
    void approveCrossTeamAccess(String approverId, String requestId);

    // E3 — cùng quyền/guard IDOR-generic như E2, chỉ đổi status.
    void rejectCrossTeamAccess(String approverId, String requestId);

    /**
     * E4 — thu hồi ProfileAccess đã cấp (hard-delete, giống D2). Caller phải OWNER/ADMIN của
     * chính profileId. Lưu ý: ProfileAccess không lưu vết "được cấp qua cross-team hay không" nên
     * thao tác này cũng xoá được access cấp qua đường khác nếu gọi trên đúng cặp (profileId, userId).
     */
    void removeCrossTeamAccess(String callerId, String profileId, String targetUserId);

    // E5 — danh sách request PENDING nhắm vào 1 Profile, chỉ OWNER/ADMIN của Profile đó xem được.
    List<ProfileAccessRequestResponse> getPendingCrossTeamRequests(String callerId, String profileId);
}
