package xyz.hustlytasker.portal.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ClientTaskRequestRepository extends JpaRepository<ClientTaskRequest, String> {

    // F10 msg#27 — hộp thư chỉ liệt kê NEW/REVIEWING, ACCEPTED/REJECTED "ẩn khỏi inbox" (msg#41/#52).
    Page<ClientTaskRequest> findByWorkspaceIdAndStatusIn(
            String workspaceId, Collection<ClientRequestStatus> statuses, Pageable pageable);

    // F10 A3 — badge đếm số yêu cầu chưa xử lý.
    long countByWorkspaceIdAndStatusIn(String workspaceId, Collection<ClientRequestStatus> statuses);

    // F10 msg#32/#45 — id + workspaceId + profileId, không bao giờ findById một mình: cùng khuôn IDOR
    // đứng của TaskRepository/WorkspaceMemberRepository trong toàn dự án.
    Optional<ClientTaskRequest> findByIdAndWorkspaceIdAndProfileId(String id, String workspaceId, String profileId);

    // N79 (đợt rà SQL 2026-10-29) — cùng ba điều kiện IDOR như trên, nhưng khoá dòng tới hết transaction: accept/reject
    // kiểm "đã ACCEPTED" SAU khi có khoá, nên hai lượt song song không còn cùng thấy NEW rồi cùng tạo Task.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT r FROM ClientTaskRequest r
             WHERE r.id = :id AND r.workspaceId = :workspaceId AND r.profileId = :profileId
            """)
    Optional<ClientTaskRequest> findByIdAndWorkspaceIdAndProfileIdForUpdate(@Param("id") String id,
                                                                            @Param("workspaceId") String workspaceId,
                                                                            @Param("profileId") String profileId);

    // Trang "Requests" của portal — mọi yêu cầu trong phạm vi một ClientShareLink (profile + workspace ACTIVE + client/brand
    // con), mới nhất trước. Top100 là trần của một trang xem lại, không phải phân trang: caller phải chặn tập rỗng trước
    // khi gọi (IN () không hợp lệ ở một số provider).
    List<ClientTaskRequest> findTop100ByProfileIdAndWorkspaceIdInAndClientIdInOrderByCreatedAtDesc(
            String profileId, Collection<String> workspaceIds, Collection<Integer> clientIds);

    // Trang "Files" của portal — id các Task sinh ra từ yêu cầu của khách trong phạm vi link (F10 accept ghi taskId). Không
    // trần Top100 như trang Requests: file của một yêu cầu cũ không được biến mất chỉ vì khách đã gửi thêm 100 yêu cầu mới.
    // Caller vẫn phải kiểm lại Task còn trong phạm vi (TaskRepository.findPortalTaskIdsByIdIn) — staff đổi client của Task
    // sau khi duyệt thì yêu cầu ở lại đây nhưng file không còn là của khách này.
    @Query("""
            SELECT DISTINCT r.taskId FROM ClientTaskRequest r
             WHERE r.profileId = :profileId
               AND r.workspaceId IN :workspaceIds
               AND r.clientId IN :clientIds
               AND r.status = :status
               AND r.taskId IS NOT NULL
            """)
    List<String> findRequestedTaskIds(@Param("profileId") String profileId,
                                      @Param("workspaceIds") Collection<String> workspaceIds,
                                      @Param("clientIds") Collection<Integer> clientIds,
                                      @Param("status") ClientRequestStatus status);
}
