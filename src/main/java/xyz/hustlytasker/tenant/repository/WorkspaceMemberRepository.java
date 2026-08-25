package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface WorkspaceMemberRepository extends JpaRepository<WorkspaceMember, String> {

    Optional<WorkspaceMember> findByUserIdAndWorkspaceId(String userId, String workspaceId);

    List<WorkspaceMember> findByWorkspaceId(String workspaceId);

    // F05 (review 2026-08-21): lọc role ngay trong query cho TaskAdminNotifier. Bản cũ gọi
    // findByWorkspaceId rồi filter OWNER/ADMIN trong Java — kéo cả roster về trên đúng đường nóng
    // nhất của F05 (claim, 60 lần/giờ/user), trong khi tập cần lấy chỉ là vài admin.
    List<WorkspaceMember> findByWorkspaceIdAndRoleIn(String workspaceId, Collection<WorkspaceRole> roles);

    @CrossWorkspaceQuery("Toàn bộ membership của CHÍNH người dùng, xuyên mọi workspace họ tham gia " +
            "(landing page) — scoped theo userId, đúng trục tenancy cho view này.")
    List<WorkspaceMember> findByUserId(String userId);

    boolean existsByUserIdAndWorkspaceId(String userId, String workspaceId);

    long countByWorkspaceIdAndRole(String workspaceId, WorkspaceRole role);

    // F02-5: lọc ngay trong query theo profileId + status thay vì findByUserId() lấy MỌI membership
    // của user trên toàn hệ thống rồi filter in-memory. WorkspaceMember không map association tới
    // Workspace (chỉ giữ workspaceId dạng text) nên phải dùng entity join tường minh.
    @CrossWorkspaceQuery("Scoped theo profileId (tenancy rộng hơn workspace, F02) — xuyên mọi " +
            "workspace CỦA profile đó, không phải 1 workspaceId cụ thể; profile mới là ranh giới đúng.")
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
