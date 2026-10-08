package xyz.hustlytasker.portal.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.portal.entity.AuditLog;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Không khai báo phương thức ghi tường minh nào — {@code save()} kế thừa từ {@code JpaRepository} được gọi
 * DUY NHẤT bởi {@link xyz.hustlytasker.portal.audit.AuditLogServiceImpl}, cùng module. F13 (2026-08-30, D3)
 * là caller đầu tiên viết thật, qua cổng đó chứ không phải gọi interface này trực tiếp từ module khác — xem
 * javadoc {@link AuditLog} và {@link xyz.hustlytasker.portal.audit.AuditLogService}.
 *
 * <h2>P7 Giai đoạn B (2026-09-03) — đường ĐỌC, HAI TRỤC</h2>
 *
 * Trước lượt này bảng có đường ghi (15 điểm) và đúng MỘT người đọc: feed hoạt động của F11, giới hạn trong
 * một Task. {@code grep AuditLog} trên mọi {@code *Controller.java} trả 0 kết quả — ghi vào bảng rồi nhưng
 * không API nào xem được. Sáu method dưới đây là đường đọc đó, ba cặp:
 * <b>danh sách có lọc + phân trang</b>, <b>các loại {@code action} đã từng xảy ra</b>, <b>các actor đã từng
 * hành động</b> — đúng ba action mà sequence diagram msg#3 gọi song song bằng {@code Promise.all}.
 *
 * <h3>Vì sao MỖI thứ có HAI bản, không phải một bản với tham số tenant chung</h3>
 * {@code AuditLog} có hai trục tenant và chúng KHÔNG lồng nhau: {@code workspaceId} nullable, và 5 trong 15
 * điểm ghi cố ý ghi {@code null} vào đó vì hành động của chúng ở cấp profile ({@code BillingProfile},
 * {@code BonusConfig}, {@code ClientShareLink}). Gộp hai trục vào một method có cờ sẽ tạo ra một truy vấn
 * mà ý nghĩa bảo mật của nó phụ thuộc giá trị tham số lúc chạy — thứ không đọc được từ chữ ký, không kiểm
 * được bằng {@code WorkspaceScopedRepositoryTest}, và sẽ trả ra dữ liệu sai tenant nếu ai đó truyền nhầm.
 * Hai method riêng thì mỗi cái có đúng một nghĩa, và guard tương ứng nằm ngay ở service gọi nó.
 *
 * <h3>Vì sao có tiêu chí phụ {@code a.id desc}</h3>
 * Sequence msg#14 chỉ vẽ {@code orderBy createdAt desc}, và cột đó là {@code timestamp(3)} — mili giây.
 * Một lượt ghi hàng loạt (cron, hoặc một thao tác đẻ ra nhiều dòng) hoàn toàn có thể tạo nhiều dòng TRÙNG
 * {@code createdAt}. Postgres <b>không hứa</b> thứ tự nào cho các dòng bằng nhau, và không hứa thứ tự ấy
 * giống nhau giữa hai lần chạy — nên với {@code LIMIT/OFFSET}, một dòng có thể hiện ở CẢ trang 0 lẫn
 * trang 1 trong khi một dòng khác không hiện ở đâu. Một nhật ký audit bỏ sót dòng thì vô dụng đúng lúc
 * cần nhất.
 *
 * <p>{@code id} là sequence tăng dần nên nó vừa phá được thế hoà vừa cho thứ tự phụ có nghĩa (mới nhất
 * trước, cùng chiều với {@code createdAt}). Đây KHÔNG phải đổi hành vi diagram quy định — diagram không
 * nói gì về thế hoà; nó chỉ biến một thứ tự KHÔNG XÁC ĐỊNH thành xác định.
 *
 * <p><b>Thực nghiệm, nói thẳng:</b> test {@code pagingThroughEveryPageYieldsEachRowExactlyOnce} (12 dòng
 * ép TRÙNG {@code createdAt}) xanh cả TRƯỚC lẫn SAU khi thêm tiêu chí phụ này. Tức đây là vá một rủi ro
 * TIỀM ẨN, không phải một lỗi đã quan sát được: trên bảng nhỏ, không ghi đồng thời, Postgres tình cờ trả
 * về thứ tự nhất quán. Điều đó có thể đổi khi bảng lớn lên, khi planner chọn parallel scan, hoặc sau một
 * lượt VACUUM — và lúc đó sẽ không ai nối được triệu chứng với nguyên nhân.
 *
 * <h3>Vì sao {@code order by} nằm TRONG câu JPQL chứ không giao cho {@code Pageable}</h3>
 * Sequence msg#14 vẽ {@code orderBy createdAt desc} như một phần của chính action, không phải một tuỳ chọn
 * của người gọi. Ghim vào câu truy vấn thì mọi caller — kể cả caller chưa viết — thừa hưởng đúng thứ tự đó;
 * giao cho {@code Pageable} thì một {@code PageRequest.of(0, 25)} trần (không sort) sẽ âm thầm trả về thứ
 * tự do database quyết định. Service truyền {@code Pageable} KHÔNG sort; Spring Data suy câu {@code count}
 * và bỏ mệnh đề {@code order by} khỏi nó.
 */
@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    /** {@code getTaskActivityFeed} — lọc cả {@code workspaceId} lẫn {@code targetId}, không tin riêng
     * {@code targetId} (cùng kỷ luật phòng-thủ-hai-lớp mà {@code casClaim}/{@code TaskAccessGuard} đã lập).
     *
     * <p><b>⚠️ Câu này hôm nay LUÔN trả về rỗng</b> và đó không phải bug của nó: không điểm ghi nào trong 15
     * điểm hiện có dùng {@code targetType = "Task"} (8 giá trị đang được ghi: {@code BillingProfile},
     * {@code BonusConfig}, {@code Client}, {@code ClientShareLink}, {@code Payment}, {@code Payroll},
     * {@code PayrollLock}, {@code Workspace}). Xem {@code HISTORY_CODE_REVIEWS.md} §13.1 (P7-1). */
    List<AuditLog> findByWorkspaceIdAndTargetTypeAndTargetIdOrderByCreatedAtAsc(
            String workspaceId, String targetType, String targetId);

    // ------------------------------------------------------------------------------------------------
    // Trục 1 — workspace. Guard: WorkspaceAccessService.verifyAccess(..., WorkspaceRole.ADMIN).
    // ------------------------------------------------------------------------------------------------

    /**
     * msg#12-14 — {@code build where theo filters}, rồi {@code count} + {@code findMany ... skip-take}.
     * Cả bốn filter đều tuỳ chọn, dùng khuôn {@code (:x is null or ...)} đã có ở
     * {@code TaskRepository} B4 thay vì bốn derived method cho từng tổ hợp.
     *
     * <p>Khoảng ngày là {@code [from, to]} ĐÓNG hai đầu — người dùng chọn "ngày 3/9" thì mong dòng lúc
     * 23:59:59 ngày đó cũng vào; service chịu trách nhiệm đẩy {@code to} tới cuối ngày.
     */
    @Query("""
            select a from AuditLog a
            where a.workspaceId = :workspaceId
              and (:action is null or a.action = :action)
              and (:actorUserId is null or a.actorUserId = :actorUserId)
              and (cast(:from as LocalDateTime) is null or a.createdAt >= :from)
              and (cast(:to as LocalDateTime) is null or a.createdAt <= :to)
            order by a.createdAt desc, a.id desc
            """)
    Page<AuditLog> searchByWorkspaceId(@Param("workspaceId") String workspaceId,
                                       @Param("action") String action,
                                       @Param("actorUserId") String actorUserId,
                                       @Param("from") LocalDateTime from,
                                       @Param("to") LocalDateTime to,
                                       Pageable pageable);

    /**
     * {@code getAuditLogActionTypes} — nguồn cho dropdown lọc. Chỉ trả về {@code action} ĐÃ TỪNG xảy ra
     * trong chính workspace này, không phải một danh sách hằng số: một danh sách cứng sẽ hiện những lựa
     * chọn không lọc ra dòng nào, và sẽ lỗi thời ngay lần ai đó thêm một {@code action} mới.
     */
    @Query("select distinct a.action from AuditLog a where a.workspaceId = :workspaceId order by a.action")
    List<String> findDistinctActionsByWorkspaceId(@Param("workspaceId") String workspaceId);

    /**
     * {@code getAuditLogActors} — msg#14 vẽ {@code findMany include actor}. {@code AuditLog} giữ
     * {@code actorUserId} là khoá THÔ (không {@code @ManyToOne} — nguyên tắc F05 R1 cho khoá xuyên module),
     * nên tên hiển thị phải lấy bằng một {@code join} tường minh sang {@code User}. Cạnh
     * {@code portal -> user::entity} đã có sẵn từ F11, không phải cạnh mới.
     *
     * <p>Chỉ ba trường {@code id}/{@code username}/{@code nickname} — đúng bằng những gì class diagram vẽ
     * cho {@code User}. Không trả {@code email}/{@code phoneNumber}/{@code payment*}: một dropdown lọc
     * không cần chúng, và bảng {@code User} có đủ thứ không nên đi ra ngoài kèm một danh sách actor.
     *
     * <p>{@code join} (inner) chứ không {@code left join}: dòng có {@code actorUserId = null} (cron, xem
     * {@code workspace.hard_deleted}) hoặc trỏ tới user đã bị xoá ({@code ON DELETE SET NULL}) thì không có
     * actor để hiện — chúng vẫn nằm trong danh sách audit, chỉ là không xuất hiện trong bộ lọc actor.
     */
    @Query("""
            select distinct u.id as id, u.username as username, u.nickname as nickname
            from AuditLog a join User u on u.id = a.actorUserId
            where a.workspaceId = :workspaceId
            order by u.username
            """)
    List<ActorProjection> findDistinctActorsByWorkspaceId(@Param("workspaceId") String workspaceId);

    // ------------------------------------------------------------------------------------------------
    // Trục 2 — profile. Guard: ProfileAccessService.verifyAccess(..., ProfileRole.ADMIN).
    //
    // Cả ba câu dưới đây CỐ Ý không lọc workspaceId — đó là toàn bộ lý do chúng tồn tại (Q-P7-2/5). Không
    // có @CrossWorkspaceQuery thì WorkspaceScopedRepositoryTest coi chúng là lỗ hổng thật và build đỏ, đúng
    // như nó nên làm: "không lọc workspaceId" phải là một tuyên bố có chữ ký, không phải một sự im lặng.
    // ------------------------------------------------------------------------------------------------

    /**
     * Bản profile-scoped của {@link #searchByWorkspaceId}. Đây là câu DUY NHẤT đọc được 5 loại dòng mà
     * {@code workspaceId} của chúng là {@code null} — trước {@code V14} chúng vô hình với mọi đường đọc.
     */
    @CrossWorkspaceQuery("P7 Q-P7-6 — trục tenant thứ hai, scope theo profileId (cột V14). Cố ý không lọc "
            + "workspaceId: mục đích của chính câu này là đọc được cả những dòng có workspaceId = null "
            + "(hành động cấp profile: BillingProfile, BonusConfig, ClientShareLink). Guard tương ứng là "
            + "ProfileAccessService.verifyAccess(..., ProfileRole.ADMIN), không phải WorkspaceAccessService.")
    @Query("""
            select a from AuditLog a
            where a.profileId = :profileId
              and (:action is null or a.action = :action)
              and (:actorUserId is null or a.actorUserId = :actorUserId)
              and (cast(:from as LocalDateTime) is null or a.createdAt >= :from)
              and (cast(:to as LocalDateTime) is null or a.createdAt <= :to)
            order by a.createdAt desc, a.id desc
            """)
    Page<AuditLog> searchByProfileId(@Param("profileId") String profileId,
                                     @Param("action") String action,
                                     @Param("actorUserId") String actorUserId,
                                     @Param("from") LocalDateTime from,
                                     @Param("to") LocalDateTime to,
                                     Pageable pageable);

    /** Bản profile-scoped của {@link #findDistinctActionsByWorkspaceId}. */
    @CrossWorkspaceQuery("P7 Q-P7-6 — cùng lý do searchByProfileId: scope theo profileId, guard bằng "
            + "ProfileAccessService. Danh sách action của một profile PHẢI gồm cả action cấp profile, "
            + "vốn có workspaceId = null.")
    @Query("select distinct a.action from AuditLog a where a.profileId = :profileId order by a.action")
    List<String> findDistinctActionsByProfileId(@Param("profileId") String profileId);

    /** Bản profile-scoped của {@link #findDistinctActorsByWorkspaceId}. */
    @CrossWorkspaceQuery("P7 Q-P7-6 — cùng lý do searchByProfileId: scope theo profileId, guard bằng "
            + "ProfileAccessService. Chỉ trả id/username/nickname, đúng ba trường class diagram vẽ.")
    @Query("""
            select distinct u.id as id, u.username as username, u.nickname as nickname
            from AuditLog a join User u on u.id = a.actorUserId
            where a.profileId = :profileId
            order by u.username
            """)
    List<ActorProjection> findDistinctActorsByProfileId(@Param("profileId") String profileId);

    /** Ba trường của {@code User} mà class diagram P7 vẽ, không hơn. */
    interface ActorProjection {

        String getId();

        String getUsername();

        String getNickname();
    }

    // ------------------------------------------------------------------------------------------------
    // BG4 / N18 — retention theo gói (D-BG-7). Chủ của cửa sổ là PROFILE: hàng khớp khi profileId trùng, HOẶC
    // workspaceId thuộc workspace của profile đó (hàng cấp workspace có thể không mang profileId — V14 chỉ
    // thêm trục thứ hai cho hàng cấp profile). Hàng cả hai cột null (hệ thống) không bao giờ khớp ⇒ không đụng.
    // ------------------------------------------------------------------------------------------------

    /** Số hàng quá {@code cutoff} thuộc profile — sản phẩm của DRY_RUN. */
    @CrossWorkspaceQuery("BG4 retention: cửa sổ thuộc PROFILE (gói gắn vào profile), gom mọi workspace của profile trong một câu")
    @Query("select count(a) from AuditLog a where a.createdAt < :cutoff "
            + "and (a.profileId = :profileId or a.workspaceId in (select w.id from Workspace w where w.profileId = :profileId))")
    long countExpiredForProfile(@Param("profileId") String profileId, @Param("cutoff") LocalDateTime cutoff);

    /** Xoá thật — mỗi lời gọi một transaction (khuôn {@code NotificationRepository.deleteArchivedOlderThan}). */
    @Transactional
    @Modifying
    @CrossWorkspaceQuery("BG4 retention: cửa sổ thuộc PROFILE (gói gắn vào profile), gom mọi workspace của profile trong một câu")
    @Query("delete from AuditLog a where a.createdAt < :cutoff "
            + "and (a.profileId = :profileId or a.workspaceId in (select w.id from Workspace w where w.profileId = :profileId))")
    int deleteExpiredForProfile(@Param("profileId") String profileId, @Param("cutoff") LocalDateTime cutoff);
}
