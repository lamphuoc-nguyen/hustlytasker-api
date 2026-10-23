package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ReviewComment;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ReviewCommentRepository extends JpaRepository<ReviewComment, String> {

    /**
     * Danh sách comment nội bộ của một version, mới nhất trước. Khớp thẳng index
     * {@code ReviewComment_versionId_isInternal_deletedAt_createdAt_idx} — đổi thứ tự tham số ở đây
     * là đi lệch khỏi index đó.
     *
     * <p>Chỉ trả comment {@code internal=true}: F07 là phía nhân viên. Comment của khách
     * ({@code internal=false}, tạo qua F08) không hiện ở đây — đúng ranh giới {@code isInternal} mà
     * schema đã vẽ sẵn.
     *
     * <p>RV (2026-09-10): chủ dự án chốt GIỮ ranh giới này (Java là chuẩn) — nhân viên chỉ thấy comment nội bộ ở
     * đây; comment của khách đọc qua câu ngay dưới.
     */
    List<ReviewComment> findByVersionIdAndInternalTrueAndDeletedAtIsNullOrderByCreatedAtDesc(String versionId);

    /**
     * F08 — mặt kia của cùng ranh giới {@code isInternal}: những gì KHÁCH được thấy trên {@code /r/}.
     * Cũ nhất trước, ngược chiều câu trên, vì đây là một cuộc trao đổi đọc xuôi theo thời gian chứ
     * không phải một hộp thư đọc từ mới nhất.
     */
    List<ReviewComment> findByVersionIdAndInternalFalseAndDeletedAtIsNullOrderByCreatedAtAsc(String versionId);

    /** RV C4 — comment còn sống. Quyền kiểm ở service qua version của nó (comment không có cột workspaceId). */
    Optional<ReviewComment> findByIdAndDeletedAtIsNull(String id);

    /** RV D4 — id các reply còn sống của một comment gốc (ERD: reply 1 cấp, nên không cần đệ quy). */
    @Query("SELECT c.id FROM ReviewComment c WHERE c.parentId = :parentId AND c.deletedAt IS NULL")
    List<String> findLiveReplyIds(@Param("parentId") String parentId);

    /**
     * RV D4 — xoá mềm một mẻ comment. {@code deletedAt IS NULL} trong WHERE là cốt lõi: số dòng trả về là số dòng THẬT SỰ
     * vừa đổi, và {@link #decrementCommentCount} trừ đúng con số đó — hai request xoá cùng một cây chạy chồng nhau thì chỉ
     * một bên đếm được, bộ đếm không bị trừ hai lần rồi tụt dưới số comment còn sống.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ReviewComment c SET c.deletedAt = :now WHERE c.id IN :ids AND c.deletedAt IS NULL")
    int softDeleteByIds(@Param("ids") Collection<String> ids, @Param("now") LocalDateTime now);

    /**
     * RV D4 — đối xứng với {@link #incrementCommentCount}, kẹp ở 0. {@code commentCount} là số hiển thị phi chuẩn hoá
     * (không quyết định quyền của ai) nên kẹp là đủ, không cần CAS.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewVersion v
               SET v.commentCount = CASE WHEN v.commentCount > :n THEN v.commentCount - :n ELSE 0 END
             WHERE v.id = :versionId
            """)
    int decrementCommentCount(@Param("versionId") String versionId, @Param("n") int n);

    /**
     * #12: {@code $transaction} của bản Next.js cũ — tạo comment và tăng {@code commentCount} phải
     * cùng thắng hoặc cùng thua. Ở Spring, cả insert (qua {@code save}) và câu UPDATE này chạy trong
     * MỘT {@code @Transactional} ở tầng service; không cần {@code @Modifying(clearAutomatically)} vì
     * không có CAS nào ở đây — {@code commentCount} không quyết định quyền ghi của ai cả, chỉ là số
     * hiển thị, nên tăng vô điều kiện là đủ.
     */
    @Modifying
    @Query("UPDATE ReviewVersion v SET v.commentCount = v.commentCount + 1 WHERE v.id = :versionId")
    void incrementCommentCount(@Param("versionId") String versionId);

    /**
     * RV C4 — resolve một comment GỐC còn mở. {@code Q-RV-7} (chủ dự án chốt 2026-09-10): <b>giữ người resolve đầu
     * tiên</b> — đã resolve thì 0 dòng, caller coi là no-op (khác hệ cũ, nơi mỗi lần bấm ghi đè người/giờ).
     *
     * <p>Thay cho {@code resolveIfOpen} cũ (0 caller, không lọc comment gốc/đã xoá, không flush).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewComment c SET c.resolvedAt = :resolvedAt, c.resolvedById = :resolvedById
            WHERE c.id = :id AND c.parentId IS NULL AND c.resolvedAt IS NULL AND c.deletedAt IS NULL
            """)
    int resolveRootIfOpen(@Param("id") String id,
                          @Param("resolvedAt") LocalDateTime resolvedAt,
                          @Param("resolvedById") String resolvedById);

    /** RV C4 — mở lại (bỏ resolve). Chưa resolve thì 0 dòng, no-op. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewComment c SET c.resolvedAt = NULL, c.resolvedById = NULL
            WHERE c.id = :id AND c.parentId IS NULL AND c.resolvedAt IS NOT NULL AND c.deletedAt IS NULL
            """)
    int reopenRootIfResolved(@Param("id") String id);

    /**
     * #41 + RV-5: đóng mọi comment gốc còn mở trên <b>MỌI version của asset</b> khi editor báo đã sửa xong.
     *
     * <p>Thay cho bản cũ lọc theo MỘT version ({@code currentVersionId}): luồng thật là feedback nằm trên v1 → editor
     * up v2 (head đổi) → bấm "Đã sửa xong" ⇒ bản cũ resolve trên v2, không có gì, comment v1 mở mãi. Hệ cũ
     * ({@code task-sync.ts:321-328}) lấy mọi version của asset, kể cả version đã vào thùng rác — giữ đúng như vậy.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ReviewComment c SET c.resolvedAt = :resolvedAt, c.resolvedById = :resolvedById
            WHERE c.parentId IS NULL AND c.resolvedAt IS NULL AND c.deletedAt IS NULL
              AND c.versionId IN (SELECT v.id FROM ReviewVersion v WHERE v.assetId = :assetId)
            """)
    int resolveAllOpenRootCommentsOfAsset(@Param("assetId") String assetId,
                                          @Param("resolvedAt") LocalDateTime resolvedAt,
                                          @Param("resolvedById") String resolvedById);

    /**
     * F16 D9.2 — bao nhiêu {@code ReviewComment} sẽ BỊ HUỶ nếu một lô version bị purge.
     *
     * <p>{@code ReviewComment_versionId_fkey} là {@code ON DELETE CASCADE}: xoá một version cuốn theo
     * mọi comment của nó, <b>kể cả comment của KHÁCH</b> ({@code internal = false}, tạo qua F08) —
     * và class diagram của F16 KHÔNG vẽ bảng này ở đâu cả. Mất mát đó là thứ D9.2 <b>cố ý chấp nhận</b>
     * để đi đúng workflow cũ, chứ không phải thứ chưa ai biết.
     *
     * <p>Câu đếm này là một trong ba cách D9.2 giữ cho nó không thành mất mát ÂM THẦM: dry-run báo con
     * số ra log mỗi lượt, một test ghim đúng đường cascade, và H16 gác việc bật xoá thật. Không lọc
     * {@code deletedAt}: cascade không quan tâm dòng đã soft-delete hay chưa, và con số phải nói đúng
     * những gì DB sẽ làm.
     */
    @Query("SELECT count(c) FROM ReviewComment c WHERE c.versionId IN :versionIds")
    long countByVersionIdIn(@Param("versionIds") Collection<String> versionIds);

    /**
     * Velox kanban card — open feedback per version: live, unresolved top-level threads (replies aren't more feedback),
     * internal and client alike. Rows are {@code [versionId, count]}; versions with none are absent. The caller passes
     * only version ids it already scoped to one workspace (comments carry no workspaceId column).
     */
    @Query("""
            SELECT c.versionId, count(c) FROM ReviewComment c
            WHERE c.versionId IN :versionIds AND c.parentId IS NULL AND c.resolvedAt IS NULL AND c.deletedAt IS NULL
            GROUP BY c.versionId
            """)
    List<Object[]> countOpenThreadsByVersionIdIn(@Param("versionIds") Collection<String> versionIds);

    /**
     * UX core-flow B3 burst rule ({@code review.util.GuestCommentNotifier}) — the same guest session's other live ROOT comments
     * on one version, written between {@code from} and {@code to} (inclusive). A count, never rows; the version id was taken
     * from the comment just saved, already inside its link.
     */
    long countByVersionIdAndGuestSessionIdAndParentIdIsNullAndDeletedAtIsNullAndIdNotAndCreatedAtBetween(
            String versionId, String guestSessionId, String excludedCommentId, LocalDateTime from, LocalDateTime to);

    /** The same as above for REPLIES: a burst of replies is announced once, like a burst of notes. */
    long countByVersionIdAndGuestSessionIdAndParentIdIsNotNullAndDeletedAtIsNullAndIdNotAndCreatedAtBetween(
            String versionId, String guestSessionId, String excludedCommentId, LocalDateTime from, LocalDateTime to);
}
