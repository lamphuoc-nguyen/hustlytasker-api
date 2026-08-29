package xyz.hustlytasker.portal.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;

import java.util.Collection;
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
}
