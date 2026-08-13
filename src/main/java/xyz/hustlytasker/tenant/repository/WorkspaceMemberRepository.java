package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;

import java.util.List;
import java.util.Optional;

@Repository
public interface WorkspaceMemberRepository extends JpaRepository<WorkspaceMember, String> {

    Optional<WorkspaceMember> findByUserIdAndWorkspaceId(String userId, String workspaceId);

    List<WorkspaceMember> findByWorkspaceId(String workspaceId);

    List<WorkspaceMember> findByUserId(String userId);

    boolean existsByUserIdAndWorkspaceId(String userId, String workspaceId);

    long countByWorkspaceIdAndRole(String workspaceId, WorkspaceRole role);

    // F02-5: lọc ngay trong query theo profileId + status thay vì findByUserId() lấy MỌI membership
    // của user trên toàn hệ thống rồi filter in-memory. WorkspaceMember không map association tới
    // Workspace (chỉ giữ workspaceId dạng text) nên phải dùng entity join tường minh.
    @Query("""
            select m from WorkspaceMember m
            join Workspace w on w.id = m.workspaceId
            where m.userId = :userId and w.profileId = :profileId and w.status = :status
            """)
    List<WorkspaceMember> findByUserIdInProfileWithWorkspaceStatus(@Param("userId") String userId,
                                                                   @Param("profileId") String profileId,
                                                                   @Param("status") WorkspaceStatus status);

    // F02-3: đếm số Workspace ACTIVE mà user đang là OWNER trong 1 Profile — dùng chung cho cả
    // createWorkspace (D1) lẫn rollover (E4) qua WorkspaceLimitGuard.
    @Query("""
            select count(m) from WorkspaceMember m
            join Workspace w on w.id = m.workspaceId
            where m.userId = :userId and m.role = :role and w.profileId = :profileId and w.status = :status
            """)
    long countByUserIdAndRoleInProfileWithWorkspaceStatus(@Param("userId") String userId,
                                                          @Param("role") WorkspaceRole role,
                                                          @Param("profileId") String profileId,
                                                          @Param("status") WorkspaceStatus status);
}
