package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.user.entity.UserRole;

import java.time.LocalDateTime;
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

    /** The folder's marketplace switch: whether its unassigned tasks are a pool its editors may open. */
    @Query("SELECT w.marketplaceOpen FROM Workspace w WHERE w.id = :workspaceId")
    Boolean findMarketplaceOpen(@Param("workspaceId") String workspaceId);

    /**
     * OC D2 (OPEN_ITEMS N55, Q-OC-14 = a) — đối xứng cấp Workspace của {@code ProfileAccessRepository#acquireOwnersLock}; xem chú thích
     * ở đó. Key: {@code WorkspaceMemberGuard#ownersLockKey}.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireOwnersLock(@Param("key") String key);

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

    // Audit 2026-09-12: E4 (thu hồi ProfileAccess) phải gỡ theo mọi membership của user trong profile đó — MỌI status
    // workspace, kể cả SOFT_DELETED/SUSPENDED: để lại một hàng ở workspace đang trong thùng rác là người bị thu hồi
    // vẫn khôi phục/vào lại được sau này.
    @CrossWorkspaceQuery("Scoped theo profileId (tenancy rộng hơn workspace, F02) — mọi workspace CỦA profile đang " +
            "thu hồi quyền, không phải 1 workspaceId cụ thể; profile mới là ranh giới đúng.")
    @Query("""
            select m from WorkspaceMember m
            join Workspace w on w.id = m.workspaceId
            where m.userId = :userId and w.profileId = :profileId
            """)
    List<WorkspaceMember> findByUserIdInProfile(@Param("userId") String userId, @Param("profileId") String profileId);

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

    // F11 getTaskMentionTargets(taskId, workspaceId, q): WorkspaceMember tự thân không có tên/email để
    // tìm — join sang User (đúng khuôn join Workspace ở trên, entity không liên kết @ManyToOne, chỉ join
    // JPQL tường minh). Loại role=CLIENT (HT-026, xem F11 checklist §1) — hiện tại là code chết vì chưa
    // có User nào mang role đó, giữ lại vì diagram vẽ tường minh và một tính năng đăng nhập khách trong
    // tương lai có thể bắt đầu dùng tới. Trả về projection thay vì WorkspaceMember trần để caller (portal)
    // không phải load lại từng User một (N+1) chỉ để lấy tên hiển thị.
    // F11 (phát hiện lúc chạy test thật, không phải lúc đọc code): hằng số enum viết thẳng vào JPQL
    // (`u.role <> xyz.hustlytasker.user.entity.UserRole.CLIENT`) khiến Hibernate cast literal sang tên
    // type CHỮ THƯỜNG (`'CLIENT'::UserRole`, không dấu ngoặc kép) trong khi type Postgres thật là
    // `"UserRole"` (native enum, quoted mixed-case) — lỗi y hệt F06 đã ghi lại với
    // `ReviewPipelineStatus` (`type "reviewpipelinestatus" does not exist`). Compile sạch, chỉ vỡ lúc
    // chạy vì đây là lần đầu tiên query này thực sự được gọi (F11 Giai đoạn D). Truyền enum qua bind
    // parameter thay vì literal — Hibernate tự resolve đúng type quoted khi giá trị đến từ tham số.
    @Query("""
            select u.id as userId, u.displayName as displayName, u.username as username, u.email as email
            from WorkspaceMember m
            join User u on u.id = m.userId
            where m.workspaceId = :workspaceId
              and u.role <> :excludedRole
              and (lower(u.displayName) like lower(concat('%', :q, '%'))
                   or lower(u.username) like lower(concat('%', :q, '%'))
                   or lower(u.email) like lower(concat('%', :q, '%')))
            order by u.displayName
            """)
    List<MentionCandidate> searchMentionableMembers(@Param("workspaceId") String workspaceId, @Param("q") String q,
                                                      @Param("excludedRole") UserRole excludedRole);

    interface MentionCandidate {
        String getUserId();

        String getDisplayName();

        String getUsername();

        String getEmail();
    }

    /**
     * P6 `H9` (2026-09-05, chủ dự án chốt {@code Q7}/{@code P6-22}) — thùng rác Workspace nay theo
     * <b>quyền sở hữu workspace</b>, không theo {@code ProfileRole.OWNER} nữa.
     *
     * <p>Trả về đúng những workspace mà caller <b>khôi phục được</b>: {@code restoreWorkspace} đòi
     * {@code WorkspaceRole.OWNER}, nên danh sách và nút bấm cuối cùng nói cùng một thứ. Trước lượt này
     * hai đường đi lệch nhau và đó chính là {@code P6-22}.
     *
     * <p>Lọc role <b>trong query</b>, không kéo cả roster về rồi lọc ở Java — cùng lý lẽ
     * {@code findByProfileIdAndRoleIn} của F09 D1.
     */
    @CrossWorkspaceQuery("Scoped theo profileId (tenancy rộng hơn workspace, F02) — liệt kê thùng rác " +
            "Workspace của MỘT profile, nên phạm vi đúng là profile chứ không phải một workspaceId.")
    @Query("""
            select w from Workspace w
            join WorkspaceMember m on m.workspaceId = w.id
            where m.userId = :userId and m.role = :role
              and w.profileId = :profileId and w.status = :status
            order by w.deletedAt desc
            """)
    List<Workspace> findTrashedWorkspacesOwnedBy(@Param("userId") String userId,
                                                 @Param("profileId") String profileId,
                                                 @Param("role") WorkspaceRole role,
                                                 @Param("status") WorkspaceStatus status);

    /**
     * AF D3 (Q-AF-2 (c)) — chủ mới thành OWNER của một workspace chủ cũ đang sở hữu: thêm hàng nếu chưa là thành viên, nâng hàng có
     * sẵn nếu đã là. Native {@code ON CONFLICT} thay vì find-rồi-save: một lượt accept lời mời song song của cùng người vào cùng
     * workspace không làm nổ unique {@code "WorkspaceMember_userId_workspaceId_key"} (save() với entity mới là INSERT trần).
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO "WorkspaceMember" (id, "userId", "workspaceId", role, "joinedAt")
            VALUES (gen_random_uuid()::text, :userId, :workspaceId, 'OWNER', :joinedAt)
            ON CONFLICT ("userId", "workspaceId") DO UPDATE SET role = 'OWNER'
            """, nativeQuery = true)
    int upsertOwner(@Param("userId") String userId, @Param("workspaceId") String workspaceId, @Param("joinedAt") LocalDateTime joinedAt);

    /**
     * Agency invites (V109) — an agency member joins a folder because a task there was assigned to them. {@code ON CONFLICT DO
     * NOTHING}: two assignments racing to add the same person must both succeed, and a member keeps their row and role untouched.
     * Returns 1 when the row was added.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO "WorkspaceMember" (id, "userId", "workspaceId", role, "joinedAt", "assignedOnly")
            VALUES (gen_random_uuid()::text, :userId, :workspaceId, 'MEMBER', :joinedAt, true)
            ON CONFLICT ("userId", "workspaceId") DO NOTHING
            """, nativeQuery = true)
    int insertAssignedOnly(@Param("userId") String userId, @Param("workspaceId") String workspaceId, @Param("joinedAt") LocalDateTime joinedAt);

    /** AF D3 — hạ chủ cũ trong một workspace; bulk để không trộn entity đã nạp với hàng native vừa ghi ở {@link #upsertOwner}. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE WorkspaceMember m SET m.role = :role WHERE m.userId = :userId AND m.workspaceId = :workspaceId")
    int updateRole(@Param("userId") String userId, @Param("workspaceId") String workspaceId, @Param("role") WorkspaceRole role);
}
