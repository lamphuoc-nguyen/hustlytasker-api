package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface WorkspaceInvitationRepository extends JpaRepository<WorkspaceInvitation, String> {

    // Probe pattern: filters by invitedUserId in the WHERE clause itself, so a foreign invitation
    // and a non-existent id return the same empty Optional — no separate ownership check needed.
    Optional<WorkspaceInvitation> findByIdAndInvitedUserId(String id, String invitedUserId);

    // Ưu tiên 2 (C3-scope): trước bản vá này revokeInvitation() lọc workspace bằng
    // `.filter(inv -> inv.getWorkspaceId().equals(workspaceId))` SAU khi fetch — đúng dạng "mỗi query
    // tự viết tay, dễ quên" mà audit chỉ ra. Đẩy điều kiện vào query, cùng khuôn với
    // TaskRepository.findByIdAndWorkspaceId.
    Optional<WorkspaceInvitation> findByIdAndWorkspaceId(String id, String workspaceId);

    Optional<WorkspaceInvitation> findByWorkspaceIdAndInvitedUserIdAndStatus(
            String workspaceId, String invitedUserId, InvitationStatus status);

    // C3 (F0 lazy-check constraint): "pending" reads must filter expiresAt too, not just status —
    // status can lag reality until something lazily writes EXPIRED on read/accept/decline.
    @CrossWorkspaceQuery("Danh sách lời mời ĐANG CHỜ của chính người dùng, xuyên mọi workspace họ " +
            "được mời — scoped theo invitedUserId (trục tenancy đúng ở đây), không phải 1 workspace.")
    List<WorkspaceInvitation> findByInvitedUserIdAndStatusAndExpiresAtAfter(
            String invitedUserId, InvitationStatus status, LocalDateTime now);

    // F1: lịch sử mời của 1 Workspace — mọi status (không chỉ PENDING như C3), mới nhất trước.
    List<WorkspaceInvitation> findByWorkspaceIdOrderByCreatedAtDesc(String workspaceId);

    List<WorkspaceInvitation> findByWorkspaceIdAndStatusOrderByCreatedAtDesc(String workspaceId, InvitationStatus status);

    // C1 bước 4 — CAS helper dùng chung cho mọi transition cần chống race check-then-write (accept
    // hiện tại; Giai đoạn E's approve có thể tái dùng nếu cần). Bulk @Modifying bypass persistence
    // context nên clearAutomatically=true để findById ngay sau đó trong cùng transaction đọc lại
    // đúng state mới, không phải bản cache cũ.
    @Modifying(clearAutomatically = true)
    @Query("UPDATE WorkspaceInvitation w SET w.status = :newStatus, w.respondedAt = :respondedAt " +
            "WHERE w.id = :id AND w.status = :expectedStatus")
    int casUpdateStatus(@Param("id") String id,
                         @Param("expectedStatus") InvitationStatus expectedStatus,
                         @Param("newStatus") InvitationStatus newStatus,
                         @Param("respondedAt") LocalDateTime respondedAt);

    /**
     * AF D5 — E4 gỡ một người khỏi profile xoá cứng MỌI hàng lời mời của họ ở mọi workspace (mọi trạng thái) của profile đó. Lý do
     * gốc "mọi status": unique V1 {@code (workspaceId, invitedUserId, status)} phủ mọi status, nên hàng ACCEPTED còn sót làm lượt accept
     * sau khi được mời lại va unique. OC D1 (V50) thu unique về partial {@code WHERE status = 'PENDING'} nên va không còn (N54 đóng);
     * vẫn xoá mọi status vì người đã rời profile không cần giữ lịch sử mời ở đó.
     */
    @CrossWorkspaceQuery("Gỡ một người khỏi PROFILE dọn lời mời của họ ở mọi workspace thuộc profile đó — phạm vi đúng là profile, " +
            "không phải một workspaceId.")
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM WorkspaceInvitation i WHERE i.invitedUserId = :userId " +
            "AND i.workspaceId IN (SELECT w.id FROM Workspace w WHERE w.profileId = :profileId)")
    int deleteByInvitedUserIdInProfile(@Param("userId") String userId, @Param("profileId") String profileId);
}
