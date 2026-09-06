package xyz.hustlytasker.analytics.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.analytics.entity.Event;

import java.time.LocalDateTime;
import java.util.List;

/**
 * P4 Giai đoạn F — bảng sự kiện đo lường.
 *
 * <h2>⚠️ ĐỌC TRƯỚC KHI THÊM METHOD — bảng này KHÔNG có cột tenant nào</h2>
 * {@code Event} có {@code sessionId}, {@code userId}, {@code eventType}, {@code featureName},
 * {@code metadata}, {@code createdAt} — <b>không</b> {@code workspaceId}, <b>không</b>
 * {@code profileId}. Nó vì thế không implement {@code WorkspaceScopedEntity} và
 * {@code WorkspaceScopedRepositoryTest} <b>KHÔNG soi file này</b>. Cùng hình dạng
 * {@code UserPresence} ({@code P4-4}) và {@code AnalyticsSession}; {@code N16} vẫn mở.
 *
 * <h2>LUẬT: trục tenant chỉ tồn tại sau khi JOIN sang {@code AnalyticsSession}</h2>
 * Mọi câu đọc trả về nhiều hàng phải {@code JOIN AnalyticsSession s ON s.id = e.sessionId} rồi lọc
 * {@code s.profileId = :profileId} — đúng cách hệ cũ lồng
 * {@code where: { session: { workspace: { profileId } } }}, chỉ khác là bản port lọc bằng một cột
 * <b>có dữ liệu</b> ({@code P4-26}: cột hệ cũ lọc theo là {@code NULL} ở 100% số hàng, nên ba màn
 * hình đó luôn rỗng). Bỏ mệnh đề JOIN đi thì câu lệnh thành "mọi sự kiện của MỌI tenant" và không
 * test tự động nào bắt được.
 *
 * <p><b>Fail closed:</b> sự kiện gắn vào một phiên có {@code profileId IS NULL} (người gửi nhịp tim
 * khi chưa chọn profile) không khớp với bất kỳ {@code :profileId} nào — nó không thuộc về ai cả.
 *
 * <p><b>Đường GHI</b> không lọc gì vì nó không nhận id nào từ client ngoài {@code sessionId}, và
 * chính {@code sessionId} đó đã được kiểm chủ sở hữu ở tầng service trước khi tới đây
 * ({@code P4-27}).
 */
@Repository
public interface EventRepository extends JpaRepository<Event, String> {

    /**
     * {@code F5} — {@code getRecentEventLogs}: N sự kiện gần nhất của MỘT profile, mới nhất lên đầu.
     *
     * <p>{@code LEFT JOIN} sang {@code User}: {@code Event.userId} nullable với FK
     * {@code ON DELETE SET NULL}, và trên Neon <b>cả 14 hàng hiện có đều {@code NULL}</b> (hệ cũ ghi
     * sự kiện không cần đăng nhập). Một {@code JOIN} thường sẽ âm thầm giấu đúng những hàng đó.
     *
     * <p>Thứ tự phụ {@code e.id DESC} không phải trang trí: {@code createdAt} là
     * {@code timestamp(3)} và một lô sự kiện gửi cùng lúc có thể trùng mili-giây tới từng hàng —
     * thiếu khoá phụ thì thứ tự trong lô là <b>không xác định</b> và test sẽ đỏ ngẫu nhiên.
     */
    @Query("SELECT e.id AS id, e.createdAt AS createdAt, u.username AS username, "
            + "u.nickname AS nickname, u.avatarUrl AS avatarUrl, "
            + "e.eventType AS eventType, e.featureName AS featureName "
            + "FROM Event e JOIN AnalyticsSession s ON s.id = e.sessionId "
            + "LEFT JOIN User u ON u.id = e.userId "
            + "WHERE s.profileId = :profileId "
            + "ORDER BY e.createdAt DESC, e.id DESC")
    List<EventLogProjection> findRecentByProfileId(@Param("profileId") String profileId,
                                                   Pageable pageable);

    /**
     * {@code F5} — {@code getFrictionData}: mọi sự kiện trong cửa sổ 7 ngày của MỘT profile, chỉ hai
     * cột.
     *
     * <p>Cửa sổ do caller truyền vào ({@code since}) — bean {@code Clock}, luật {@code D8}.
     */
    @Query("SELECT e.createdAt AS createdAt, e.eventType AS eventType "
            + "FROM Event e JOIN AnalyticsSession s ON s.id = e.sessionId "
            + "WHERE s.profileId = :profileId AND e.createdAt >= :since")
    List<EventTypeAtProjection> findTypesByProfileIdSince(@Param("profileId") String profileId,
                                                          @Param("since") LocalDateTime since);
}
