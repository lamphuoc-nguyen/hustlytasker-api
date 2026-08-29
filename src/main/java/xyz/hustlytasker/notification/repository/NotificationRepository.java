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
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Notification n set n.emailSentAt = :sentAt " +
            "where n.id = :id and n.emailSentAt is null")
    int claimForEmail(@Param("id") String id, @Param("sentAt") LocalDateTime sentAt);

    /**
     * msg#64 — lô thông báo chưa gửi email của một user cho cron digest. Trần 50 dòng do caller truyền qua
     * {@code Pageable} (msg#64 vẽ "up to 50"). Sắp xếp CŨ TRƯỚC ({@code asc}, ngược với danh sách chuông):
     * một email digest kể lại chuyện theo thứ tự nó xảy ra, và khi có nhiều hơn 50 dòng thì phần bị đẩy
     * sang giờ sau phải là phần MỚI nhất, không phải phần cũ nhất.
     */
    @Query("select n from Notification n " +
            "where n.userId = :userId and n.emailSentAt is null and n.isArchived = false " +
            "order by n.createdAt asc, n.id asc")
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
}
