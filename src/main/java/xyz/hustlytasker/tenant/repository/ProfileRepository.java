package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;

import java.util.List;

@Repository
public interface ProfileRepository extends JpaRepository<Profile, String> {

    /**
     * P6 C8 — gate "profile này còn dùng được không", đặt sau khi quyền đã được kiểm.
     *
     * <p>Cố ý là {@code exists} theo khoá chính chứ không phải {@code findById} rồi so status ở Java:
     * đây là câu chạy thêm trên MỌI lời gọi {@link xyz.hustlytasker.tenant.service.ProfileAccessService
     * #verifyAccess} (12 call site, 5 module), nên nó phải rẻ và không kéo entity về.
     */
    boolean existsByIdAndStatus(String id, ProfileStatus status);

    /**
     * P6 C6 — thùng rác Profile của chính caller ({@code getMyTrashedProfiles}).
     *
     * <p>Join qua {@code ProfileAccess} <b>trong query</b>, không phải lấy hết access rồi lọc ở Java:
     * cùng lý lẽ {@code ProfileAccessRepository.findByProfileIdAndRoleIn} (F09 D1) đã viết ra. Cả hai
     * entity đều thuộc {@code tenant} nên không có cạnh module nào bị mở ở đây.
     *
     * <p>Điều kiện {@code role = OWNER} là nguyên văn diagram P6 (<i>"deleteProfileAction - chỉ OWNER"</i>)
     * và đối xứng với {@code getWorkspaceTrash} (F02 D5, cũng chỉ OWNER thấy thùng rác).
     */
    @Query("""
            SELECT p FROM Profile p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProfileAccess pa
                          WHERE pa.profileId = p.id AND pa.userId = :userId AND pa.role = :role)
            ORDER BY p.deletedAt DESC
            """)
    List<Profile> findByStatusOwnedBy(@Param("status") ProfileStatus status,
                                      @Param("userId") String userId,
                                      @Param("role") ProfileRole role);

    /**
     * P6 C3 — đếm Profile còn dùng được mà caller có quyền vào, cho guard "profile cuối cùng".
     *
     * <p>⚠️ <b>KHÔNG lọc theo role.</b> Guard này hỏi <i>"xoá xong người này còn chỗ nào để vào không"</i>,
     * và một {@code ProfileAccess} bất kỳ (kể cả {@code CLIENT}) là đủ để {@code selectProfile} +
     * landing-workspace hoạt động. Lọc {@code OWNER} ở đây sẽ chặn một thao tác hoàn toàn hợp lệ —
     * người chỉ còn một profile mình sở hữu nhưng vẫn là thành viên của ba profile khác.
     */
    @Query("""
            SELECT COUNT(p) FROM Profile p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProfileAccess pa
                          WHERE pa.profileId = p.id AND pa.userId = :userId)
            """)
    long countByStatusAccessibleBy(@Param("status") ProfileStatus status, @Param("userId") String userId);

    // ⚠️ `findByStatusAndHardDeleteAfterBefore(...)` mà C1 của checklist liệt kê CỐ Ý KHÔNG có ở đây.
    // Nó chỉ phục vụ cron hard-delete profile = Giai đoạn D, và D đã BỊ LOẠI khi chủ dự án chốt
    // `Q-P6-1` = (a) (2026-09-04). C1 được viết TRƯỚC câu trả lời đó. Thêm vào giờ là dựng thêm một
    // hằng chết thứ hai bên cạnh `ProfileStatus.SOFT_DELETED` — đúng thứ `P6-5` vừa ghi lại là lỗi.
}
