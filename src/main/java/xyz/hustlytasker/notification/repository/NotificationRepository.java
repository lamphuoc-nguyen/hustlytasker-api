package xyz.hustlytasker.notification.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * F12 Giai đoạn B — trước pha này interface rỗng hoàn toàn (chỉ {@code JpaRepository}), mọi caller F03-F11
 * chỉ dùng {@code save}/{@code saveAll}.
 *
 * <p>{@link Notification} KHÔNG implements {@code WorkspaceScopedEntity} (thông báo thuộc một NGƯỜI, bảng
 * không có cột {@code workspaceId}), nên {@code WorkspaceScopedRepositoryTest} bỏ qua repository này theo
 * đúng bộ lọc cấu trúc của nó — không có "danh sách miễn trừ" nào phải khai báo ở đâu cả. Đổi lại, MỌI truy
 * vấn nhiều dòng ở đây phải tự lọc theo {@code userId}: đó là ranh giới cô lập duy nhất của bảng này.
 */
@Repository
public interface NotificationRepository extends JpaRepository<Notification, String> {

    /**
     * IDOR — nạp một thông báo theo id NHƯNG chỉ khi nó thuộc về đúng người gọi. Trả {@code Optional} rỗng
     * cho cả "không tồn tại" lẫn "của người khác", để caller ném 404 đồng nhất đúng khuôn
     * {@code PORTAL_TASK_COMMENT_NOT_FOUND} của F11 — không phân biệt hai trường hợp qua response.
     */
    Optional<Notification> findByIdAndUserId(String id, String userId);

    /**
     * Dedup của cron hạn chót (msg#5-6). Đây là mảnh DUY NHẤT của cụm 1 mà D1 KHÔNG được phép bỏ cùng với
     * cái vỏ HTTP: {@code TASK_OVERDUE} hiện được gác ngầm bởi CAS đổi status (chỉ chuyển
     * {@code IN_PROGRESS → OVERDUE} đúng một lần), nhưng {@code TASK_DEADLINE_APPROACHING} KHÔNG có
     * transition status nào để dựa vào — thiếu câu này, một task còn 2 tiếng nữa tới hạn sẽ sinh một thông
     * báo mới mỗi giờ, mỗi lượt quét.
     *
     * <p>Status automation v2 W2 (2026-10-04): the deadline cron no longer asks this — it claims each notice once per
     * (task, kind, deadline[, person]) in {@code "TaskDeadlineMark"} (V68), since a Notification row can be hard-deleted
     * by its owner and a new deadline must re-arm the reminders. Kept for tests and ad-hoc checks.
     */
    boolean existsByUserIdAndTaskIdAndType(String userId, String taskId, NotificationType type);

    /**
     * msg#30-32 — số chưa đọc trên chuông. Đã lưu trữ thì không đếm: {@code archiveNotification} đặt luôn
     * {@code isRead = true} (state diagram §4), nên vế {@code isArchived = false} về lý thuyết là thừa —
     * giữ lại vì nó diễn đạt đúng ý định "đếm những gì đang hiển thị trong chuông" mà không phải dựa vào
     * một bất biến do code khác giữ hộ.
     */
    @Query("select count(n) from Notification n " +
            "where n.userId = :userId and n.isRead = false and n.isArchived = false")
    long countUnread(@Param("userId") String userId);

    // ---- msg#34-37: danh sách phân trang theo con trỏ (keyset), KHÔNG phải offset ----
    //
    // Bốn finder thay vì một câu query duy nhất nhận cờ `unreadOnly` và con trỏ nullable. Một câu gộp sẽ
    // phải viết `(:unreadOnly = false or n.isRead = false)` và `(cast(:cursorCreatedAt as timestamp) is null
    // or ...)`: tham số bind trần trong mệnh đề `is null` là chỗ Postgres không suy ra được kiểu, và cái
    // `cast` phải thêm vào để chữa nó là loại chi tiết chỉ nổ lúc chạy thật chứ không lúc compile. Bốn câu
    // tường minh dài hơn nhưng đọc ra ngay được câu SQL nào sẽ chạy.
    //
    // Sắp xếp `createdAt desc, id desc` ở CẢ bốn câu, và con trỏ so sánh theo đúng cặp đó: `createdAt` một
    // mình không phải khoá duy nhất (hai thông báo tạo trong cùng một mili-giây là chuyện bình thường khi
    // một hành động fan-out cho nhiều người), nên thiếu vế `id` là mất hoặc lặp dòng ở ranh giới trang.

    /** Trang đầu, tất cả thông báo chưa lưu trữ. */
    @Query("select n from Notification n where n.userId = :userId and n.isArchived = false " +
            "order by n.createdAt desc, n.id desc")
    List<Notification> findFirstPage(@Param("userId") String userId, Pageable pageable);

    /**
     * VX-NOTIFICATIONS-001 — trang đầu của những thông báo ĐÃ lưu trữ. Trước đây không câu nào đọc được chúng: lưu trữ xong
     * là biến mất khỏi mọi danh sách, chỉ còn nút xoá vĩnh viễn — nghĩa là lưu trữ nhầm thì không có đường quay lại.
     */
    @Query("select n from Notification n where n.userId = :userId and n.isArchived = true " +
            "order by n.createdAt desc, n.id desc")
    List<Notification> findFirstPageArchived(@Param("userId") String userId, Pageable pageable);

    /** Trang sau con trỏ, chỉ đã lưu trữ. */
    @Query("select n from Notification n where n.userId = :userId and n.isArchived = true " +
            "and (n.createdAt < :cursorCreatedAt or (n.createdAt = :cursorCreatedAt and n.id < :cursorId)) " +
            "order by n.createdAt desc, n.id desc")
    List<Notification> findPageAfterCursorArchived(@Param("userId") String userId,
                                                   @Param("cursorCreatedAt") LocalDateTime cursorCreatedAt,
                                                   @Param("cursorId") String cursorId,
                                                   Pageable pageable);

    /** Trang đầu, chỉ chưa đọc ({@code unreadOnly = true}). */
    @Query("select n from Notification n where n.userId = :userId and n.isArchived = false " +
            "and n.isRead = false order by n.createdAt desc, n.id desc")
    List<Notification> findFirstPageUnread(@Param("userId") String userId, Pageable pageable);

    /** Trang tiếp theo, tất cả thông báo chưa lưu trữ. */
    @Query("select n from Notification n where n.userId = :userId and n.isArchived = false " +
            "and (n.createdAt < :cursorCreatedAt " +
            "     or (n.createdAt = :cursorCreatedAt and n.id < :cursorId)) " +
            "order by n.createdAt desc, n.id desc")
    List<Notification> findPageAfterCursor(@Param("userId") String userId,
                                           @Param("cursorCreatedAt") LocalDateTime cursorCreatedAt,
                                           @Param("cursorId") String cursorId,
                                           Pageable pageable);

    /** Trang tiếp theo, chỉ chưa đọc. */
    @Query("select n from Notification n where n.userId = :userId and n.isArchived = false " +
            "and n.isRead = false " +
            "and (n.createdAt < :cursorCreatedAt " +
            "     or (n.createdAt = :cursorCreatedAt and n.id < :cursorId)) " +
            "order by n.createdAt desc, n.id desc")
    List<Notification> findPageAfterCursorUnread(@Param("userId") String userId,
                                                  @Param("cursorCreatedAt") LocalDateTime cursorCreatedAt,
                                                  @Param("cursorId") String cursorId,
                                                  Pageable pageable);

    /**
     * msg#40-41 {@code markAllNotificationsRead} — một câu UPDATE, không đọc-rồi-save từng dòng. Trả về số
     * dòng đã đổi để caller báo lại đúng con số diagram vẽ.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Notification n set n.isRead = true " +
            "where n.userId = :userId and n.isRead = false and n.isArchived = false")
    int markAllRead(@Param("userId") String userId);

    /**
     * {@code clearAllArchived} — XOÁ CỨNG, không phải cờ soft-delete. Đây là ngoại lệ có chủ đích của dự án
     * (mọi feature khác giữ dòng lại bằng {@code isArchived}/{@code isDeleted}): class diagram vẽ thẳng
     * {@code deleteMany}, và không có đường xuôi nào (digest, audit) cần một thông báo đã lưu trữ rồi dọn
     * vẫn còn tồn tại. Ghi lại vì nó là ngoại lệ, không phải vì nó sai.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("delete from Notification n where n.userId = :userId and n.isArchived = true")
    int deleteAllArchived(@Param("userId") String userId);

    /**
     * msg#14 — CAS tuyển quyền gửi email cho MỘT thông báo. Cùng khuôn {@code TaskRepository.casClaim}/
     * {@code casReturn}/{@code ReviewVersionRepository} CAS: điều kiện "chưa ai gửi" nằm TRONG mệnh đề
     * {@code WHERE}, và số dòng update được LÀ câu trả lời. Trả 0 nghĩa là cron digest (hoặc một lượt
     * realtime khác) đã giành trước — caller phải im lặng bỏ qua, đó chính là msg#15
     * ({@code SKIP tránh gửi trùng}), không phải một lỗi.
     *
     * <p>Đọc-rồi-{@code save()} ở đây là sai: hai đường đua nhau trên đúng một cột, và cửa sổ giữa đọc và
     * ghi là cửa sổ gửi hai email cho cùng một thông báo.
     *
     * <p><b>F12 Giai đoạn C — BỎ {@code clearAutomatically = true}, THÊM {@code flushAutomatically = true}.</b>
     * Giai đoạn B viết method này khi chưa có ai gọi nó; Giai đoạn C nối nó vào 5 chỗ nằm GIỮA transaction
     * nghiệp vụ của module khác ({@code TaskServiceImpl}, {@code WorkspaceInvitationServiceImpl}), và ở đó
     * hai cờ này đổi nghĩa hoàn toàn:
     * <ul>
     *   <li>{@code clearAutomatically} gọi {@code EntityManager.clear()}, thứ xoá sạch persistence context
     *       <b>kể cả action queue</b> — một {@code persist} chưa flush bị vứt đi IM LẶNG, không lỗi nào
     *       được ném. Đúng cái bẫy {@code ReviewPipelineServiceImpl.notifyUploader} đã tốn 2 test để tìm
     *       ra (2026-08-24). {@code createTask} gọi {@code taskRepository.save(...)} rồi mới báo cho
     *       assignee: giữ cờ này nghĩa là <b>tạo task có người nhận thì mất luôn dòng Task</b>. Không có
     *       gì trong transaction đọc lại {@code emailSentAt} sau lời gọi này, nên cờ đó không mua được gì
     *       để đánh đổi.</li>
     *   <li>{@code flushAutomatically} thì ngược lại, PHẢI có: Hibernate chỉ tự flush theo "query space"
     *       trùng nhau, mà câu này chạm bảng {@code Notification} còn dòng chưa flush có thể là
     *       {@code Task}. Ép flush trước làm cho CAS luôn nhìn thấy dòng vừa được lưu, không phụ thuộc
     *       vào việc caller có nhớ dùng {@code saveAndFlush} hay không.</li>
     * </ul>
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("update Notification n set n.emailSentAt = :sentAt " +
            "where n.id = :id and n.emailSentAt is null")
    int claimForEmail(@Param("id") String id, @Param("sentAt") LocalDateTime sentAt);

    /**
     * F12 Giai đoạn C — nhả lại quyền tuyển của {@link #claimForEmail} khi việc gửi hỏng NGAY TẠI CHỖ.
     *
     * <p>Không có trong kế hoạch Giai đoạn B, và lý do nó phải có chỉ lộ ra lúc viết cổng email: sau khi
     * CAS thắng, {@code emailSentAt} đã khác null, nên nếu lời gọi {@code EmailService} ném ngay lập tức
     * thì dòng đó vừa KHÔNG được gửi vừa không còn nằm trong tầm quét của
     * {@link #findUndeliveredForDigest} — một thông báo biến mất im lặng khỏi cả hai đường gửi.
     *
     * <p><b>Không có vế {@code emailSentAt = :claimedAt}, và điều đó CÓ CHỦ ĐÍCH.</b> Bản đầu của method
     * này nhận thêm mốc vừa tuyển để "chỉ nhả đúng quyền tuyển của chính lượt này". Nó KHÔNG BAO GIỜ
     * khớp: {@code LocalDateTime.now()} của Java mang độ chính xác nano-giây, cột {@code timestamp} của
     * Postgres chỉ giữ micro-giây, nên giá trị đọc lại không bằng giá trị đã ghi và câu UPDATE luôn trả
     * 0 — tức lưới an toàn này im lặng không tồn tại. {@code NotificationRepositorySmokeTest} bắt được
     * ngay lượt chạy đầu; không có nó thì lỗi chỉ lộ ra khi một lần gửi thư hỏng thật trên prod.
     *
     * <p>Bỏ vế đó cũng không mất gì về đúng đắn: caller ({@code NotificationEmailGateImpl}) nhả TRONG
     * CÙNG transaction vừa tuyển, nên dòng đang bị chính transaction đó khoá ghi — không transaction
     * nào khác có thể đã đặt một mốc thật vào giữa hai bước để mà bị xoá nhầm. Vế
     * {@code emailSentAt is not null} giữ cho method này là no-op nếu ai đó gọi nó ngoài ngữ cảnh ấy.
     *
     * <p>Đường bình thường không bao giờ gọi tới đây: {@code EmailService} là {@code @Async} nên nó
     * return trước khi Resend được chạm tới, và một lỗi của Resend kết thúc ở {@code AsyncConfig}. Đây
     * là lưới an toàn cho việc dispatch async hỏng, và cho test gọi thẳng bản đồng bộ.
     */
    @Transactional
    @Modifying
    @Query("update Notification n set n.emailSentAt = null " +
            "where n.id = :id and n.emailSentAt is not null")
    int releaseEmailClaim(@Param("id") String id);

    /**
     * UX core-flow BE-FU (CO-19) — the {@code metadata} of a row that is never emailed ({@code StaffNotice.inAppOnly}):
     * owner decision D8 says the client's {@code /r/} comment notice (B3) is in-app only, "no email". The row keeps
     * {@code emailSentAt = null} (the board's Notification log then truthfully reads NOT_SENT) and
     * {@link #findUndeliveredForDigest} leaves it out by this marker. Only the marker's {@value #DELIVERY_KEY} key is
     * read; nothing else ever writes it.
     */
    String DELIVERY_KEY = "delivery";
    String IN_APP_ONLY = "IN_APP_ONLY";
    String IN_APP_ONLY_METADATA = "{\"" + DELIVERY_KEY + "\":\"" + IN_APP_ONLY + "\"}";

    /**
     * msg#64 — lô thông báo chưa gửi email của một user cho cron digest. Trần 50 dòng do caller truyền qua
     * {@code Pageable} (msg#64 vẽ "up to 50"). Sắp xếp CŨ TRƯỚC ({@code asc}, ngược với danh sách chuông):
     * một email digest kể lại chuyện theo thứ tự nó xảy ra, và khi có nhiều hơn 50 dòng thì phần bị đẩy
     * sang giờ sau phải là phần MỚI nhất, không phải phần cũ nhất.
     *
     * <p>BE-FU (CO-19): rows marked {@link #IN_APP_ONLY_METADATA} are left out IN the query, not after it — filtered in
     * Java they would stay undelivered forever and fill every batch, holding back the rows behind them. Native SQL for
     * the jsonb read; every other condition, the order and the cap are the JPQL query's as before (a row without the
     * marker — every other notice, including other in-app-only ones — is picked exactly as before).
     */
    @Query(value = "SELECT * FROM public.\"Notification\" n " +
            "WHERE n.\"userId\" = :userId AND n.\"emailSentAt\" IS NULL AND n.\"isArchived\" = false " +
            "AND (n.metadata ->> '" + DELIVERY_KEY + "') IS DISTINCT FROM '" + IN_APP_ONLY + "' " +
            "ORDER BY n.\"createdAt\" ASC, n.id ASC", nativeQuery = true)
    List<Notification> findUndeliveredForDigest(@Param("userId") String userId, Pageable pageable);

    /**
     * msg#67 — đánh dấu đã gửi cho cả lô sau khi email digest đi thành công. Vế {@code emailSentAt is null}
     * vẫn phải có dù đầu vào vừa được {@link #findUndeliveredForDigest} lọc: giữa lúc đọc lô và lúc gửi
     * xong, đường realtime có thể đã tuyển mất vài dòng trong lô đó, và mốc thời gian THẬT của lần gửi đầu
     * tiên không được ghi đè bằng mốc muộn hơn.
     *
     * <p>⚠️ Vế đó bảo vệ CỘT, KHÔNG bảo vệ khỏi việc gửi trùng. Diagram vẽ thứ tự đọc-lô → gửi → đánh dấu
     * (msg#64-67), nên vẫn còn cửa sổ giữa lúc digest đọc lô và lúc nó gửi xong để đường realtime tuyển và
     * gửi cùng một dòng — muốn đóng hẳn thì digest phải tuyển TRƯỚC khi gửi (như {@link #claimForEmail}) rồi
     * nhả lại nếu email hỏng. Đó là quyết định thứ tự của Giai đoạn C khi viết scheduler, không phải của
     * repository, nên ghi lại ở đây thay vì âm thầm đổi thứ tự diagram vẽ.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Notification n set n.emailSentAt = :sentAt " +
            "where n.id in :ids and n.emailSentAt is null")
    int markEmailDelivered(@Param("ids") Collection<String> ids, @Param("sentAt") LocalDateTime sentAt);

    // ---- F16 D4 (cron cleanup-notifications) — hai sweep theo TUỔI, không theo người -------------
    //
    // Đây là hai method đầu tiên của bảng này xoá dòng mà KHÔNG lọc userId. Mọi query nhiều dòng khác
    // ở đây phải lọc theo `userId` (xem javadoc class: đó là ranh giới cô lập duy nhất của bảng) —
    // ngoại lệ này có chủ đích và phải giữ đúng hình dạng đó: điều kiện DUY NHẤT là tuổi, nên không
    // có cách nào một workspace/người này đọc hay xoá được dữ liệu của người khác qua tham số.
    //
    // KHÔNG có `clearAutomatically = true` ở cả hai — bài học N10/F12 lấy sẵn chứ không học lại:
    // `EntityManager.clear()` vứt im lặng cả action queue, tức một `persist` chưa flush của caller
    // biến mất không lỗi. Ở đây caller là scheduler nên blast radius nhỏ, nhưng cờ đó không mua được
    // gì (không ai đọc lại entity Notification sau lời gọi này) nên bật nó là rủi ro thuần.

    /**
     * F16 D4 — thông báo ĐÃ LƯU TRỮ quá 30 ngày (cửa sổ do diagram vẽ, cấu hình được ở caller).
     *
     * <p>Khoá theo {@code createdAt}, KHÔNG phải "thời điểm lưu trữ": bảng không có cột
     * {@code archivedAt}. Hệ quả thật, ghi ra thay vì giấu: một thông báo tạo 40 ngày trước rồi mới
     * được lưu trữ hôm qua vẫn bị dọn ngay lượt tới. Đó là xấp xỉ mà schema ép, không phải lựa chọn.
     */
    @Transactional
    @Modifying
    @Query("delete from Notification n where n.isArchived = true and n.createdAt < :cutoff")
    int deleteArchivedOlderThan(@Param("cutoff") LocalDateTime cutoff);

    /**
     * F16 D4 — thông báo ĐÃ ĐỌC quá 90 ngày.
     *
     * <p>Diagram vẽ "read hơn 90 ngày", nhưng {@code Notification} <b>không có cột {@code readAt}</b>
     * (14 cột, đã kiểm) — "đã đọc được 90 ngày" là thứ không diễn đạt được. Khoá theo
     * {@code createdAt} là cách gần nhất, và vì {@code isRead} chỉ đi một chiều (false→true) nên tập
     * bị xoá luôn là tập con của "đã đọc" — không bao giờ dọn nhầm một thông báo chưa đọc.
     *
     * <p>Vế {@code isArchived = false} tránh chồng lấn với {@link #deleteArchivedOlderThan}: một dòng
     * vừa đọc vừa lưu trữ thuộc về sweep 30 ngày ở trên (ngắn hơn), và để hai câu cùng nhắm một dòng
     * chỉ làm con số log của mỗi sweep hết ý nghĩa.
     */
    @Transactional
    @Modifying
    @Query("delete from Notification n " +
            "where n.isRead = true and n.isArchived = false and n.createdAt < :cutoff")
    int deleteReadOlderThan(@Param("cutoff") LocalDateTime cutoff);
}
