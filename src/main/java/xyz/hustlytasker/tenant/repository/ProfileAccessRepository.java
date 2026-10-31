package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ProfileAccessRepository extends JpaRepository<ProfileAccess, String> {

    Optional<ProfileAccess> findByUserIdAndProfileId(String userId, String profileId);

    @xyz.hustlytasker.common.repository.CrossProfileQuery("OC D10 — mọi quyền của CHÍNH người dùng xuyên các profile họ thuộc về "
            + "(landing / chọn profile / kiểm đủ điều kiện xin quyền chéo) — trục đúng là userId, cùng khuôn "
            + "WorkspaceMemberRepository.findByUserId ở trục workspace.")
    List<ProfileAccess> findByUserId(String userId);

    boolean existsByUserIdAndProfileId(String userId, String profileId);

    /**
     * OC B2 (OPEN_ITEMS N47-6) — hai người có chung ít nhất một profile ở trạng thái {@code status} không. Dùng cho
     * {@code GET /api/v1/users/{username}}: chỉ đồng nghiệp mới tra được nhau. Profile trong thùng rác không tính.
     */
    @Query("SELECT COUNT(a) > 0 FROM ProfileAccess a, ProfileAccess b, Profile p "
            + "WHERE a.profileId = b.profileId AND p.id = a.profileId "
            + "AND a.userId = :callerUserId AND b.userId = :targetUserId AND p.status = :status")
    boolean existsSharedProfileInStatus(@Param("callerUserId") String callerUserId,
                                        @Param("targetUserId") String targetUserId,
                                        @Param("status") xyz.hustlytasker.tenant.entity.ProfileStatus status);

    // Row-level data only — B4 (getProfileMembers) enriches with username/displayName/avatarUrl by
    // calling the user module's exposed service/repository per userId, not via a cross-module join
    // here (tenant must not query another module's table directly).
    List<ProfileAccess> findByProfileId(String profileId);

    // F03-2: đếm OWNER còn lại của 1 Profile cho ProfileMemberGuard.ensureNotLastOwner — đối xứng
    // với WorkspaceMemberRepository.countByWorkspaceIdAndRole ở cấp Workspace.
    long countByProfileIdAndRole(String profileId, ProfileRole role);

    /**
     * OC D2 (OPEN_ITEMS N55, Q-OC-14 = a) — {@code pg_advisory_xact_lock}: tự giải phóng khi transaction hiện tại commit/rollback,
     * cùng khuôn {@code PayrollLockRepository}/{@code InvoiceRepository}/{@code ProjectRepository}. Guard "OWNER cuối" cầm khoá này
     * TRƯỚC khi đếm, để lượt hạ/gỡ OWNER thứ hai của cùng profile đếm lại sau khi lượt đầu commit. Không khoá hàng {@code Profile}:
     * hàng đó nóng (đổi tên, quota, billing) và không nên xếp hàng sau một lượt gỡ thành viên. Key: {@code ProfileMemberGuard#ownersLockKey}.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireOwnersLock(@Param("key") String key);

    /**
     * Agency invites (V109) — one person's membership of one agency, for the length of the transaction. Assigning them to a folder
     * and removing them from the agency hold it: without it the removal could delete their folder rows, then an assignment that had
     * already read their access could add one back, and a person out of the agency would keep that folder for good.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireMemberLock(@Param("key") String key);

    // F09 D1 (msg#42 notifyProfileAdminsOfRequest) — lọc role NGAY trong query, cùng lý do
    // WorkspaceMemberRepository.findByWorkspaceIdAndRoleIn của F05: không kéo cả roster về rồi lọc
    // trong Java trên một đường có thể bị anonymous token gọi lặp lại (rate-limited nhưng vẫn công khai).
    List<ProfileAccess> findByProfileIdAndRoleIn(String profileId, java.util.Collection<ProfileRole> roles);

    /**
     * AF D2/D3 — đổi role CÓ ĐIỀU KIỆN role hiện tại; trả số hàng đổi (0 hoặc 1, unique {@code (userId, profileId)}). Không dùng
     * {@code save()}: dưới Read Committed lượt thua chờ khoá hàng của lượt thắng rồi đánh giá lại {@code role IN :expectedRoles} và
     * đếm 0 — đó là thứ chặn hai lượt chuyển quyền song song cùng thắng. Enum đi qua tham số bind (không literal JPQL — bài học F11
     * với kiểu enum Postgres có tên).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ProfileAccess a SET a.role = :newRole " +
            "WHERE a.userId = :userId AND a.profileId = :profileId AND a.role IN :expectedRoles")
    int casUpdateRole(@Param("userId") String userId,
                      @Param("profileId") String profileId,
                      @Param("expectedRoles") Collection<ProfileRole> expectedRoles,
                      @Param("newRole") ProfileRole newRole);

    /**
     * AF D5 (D-AF-16) — E4 xoá quyền truy cập CÓ ĐIỀU KIỆN role vẫn là role vừa đọc. Guard của E4 đọc role trước khi có khoá hàng; một
     * D3 commit chen giữa (người này vừa thành OWNER) thì xoá theo id vẫn chạy ⇒ profile 0 OWNER. Không dùng {@code <> OWNER} như hệ cũ
     * (IR-2): Java cho một OWNER gỡ OWNER khác (F03-2).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM ProfileAccess a WHERE a.userId = :userId AND a.profileId = :profileId AND a.role = :expectedRole")
    int casDelete(@Param("userId") String userId,
                  @Param("profileId") String profileId,
                  @Param("expectedRole") ProfileRole expectedRole);
}
