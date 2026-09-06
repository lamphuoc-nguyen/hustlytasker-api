package xyz.hustlytasker.analytics.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.analytics.entity.AnalyticsSession;

import java.time.LocalDateTime;
import java.util.List;

/**
 * P4 Giai đoạn G — phiên phân tích ({@code V15__analytics_session_split.sql}).
 *
 * <h2>⚠️ ĐỌC TRƯỚC KHI THÊM METHOD — bảng này KHÔNG có {@code workspaceId}</h2>
 * Cùng hình dạng {@code UserPresenceRepository} ({@code P4-4} / {@code N16}):
 * {@code AnalyticsSession} không implement {@code WorkspaceScopedEntity}, nên
 * {@code WorkspaceScopedRepositoryTest} <b>KHÔNG soi file này</b>. Một câu đọc rò dữ liệu xuyên
 * tenant ở đây không làm test nào đỏ.
 *
 * <h2>LUẬT: trục tenant là {@code profileId} của CHÍNH bảng này</h2>
 * Khác {@code UserPresence} (phải JOIN sang {@code User}), ở đây cột tenant nằm ngay trên hàng —
 * {@code V15} tạo nó chính vì thế. Mọi câu đọc trả về nhiều hàng phải có
 * {@code s.profileId = :profileId}, và {@code profileId} truyền vào <b>phải</b> là claim
 * {@code activeProfileId} trong JWT của người gọi, không bao giờ là một tham số của thân request.
 *
 * <p><b>Fail closed:</b> hàng {@code profileId IS NULL} (người gửi nhịp tim khi chưa chọn profile)
 * không khớp {@code = :profileId} với bất kỳ giá trị nào, nên nó không rơi vào kết quả của profile
 * nào cả. Đó là hành vi đúng và {@code TrackingIntegrationTest} ghim nó — đừng "sửa" thành
 * {@code IS NULL OR =}.
 *
 * <p><b>Đường GHI</b> ({@code save}) nhận {@code id} do client cấp — xem javadoc
 * {@link AnalyticsSession} và {@code PresenceServiceImpl.upsertAnalyticsSession}: quyền sở hữu hàng
 * phải được kiểm TRƯỚC khi ghi đè, vì {@code upsert} theo một khoá client chọn là chỗ duy nhất của
 * cụm này mà người gọi trỏ được vào dữ liệu của người khác.
 */
@Repository
public interface AnalyticsSessionRepository extends JpaRepository<AnalyticsSession, String> {

    /**
     * {@code F5} — {@code getSessionTrends}: mốc bắt đầu của mọi phiên trong cửa sổ 24 giờ, của MỘT
     * profile.
     *
     * <p>Trả về danh sách {@code startTime} thô chứ không {@code GROUP BY} trong SQL, đúng như hệ cũ
     * ({@code prisma.session.findMany({ select: { startTime: true } })} rồi gom theo giờ ở tầng ứng
     * dụng). Giữ nguyên hình dạng đó là có lý do chứ không phải chép lười: nhãn giờ của biểu đồ là
     * <b>giờ địa phương của tiến trình</b>, và một {@code date_trunc('hour', ...)} trong SQL sẽ gom
     * theo múi giờ của DB — hai kết quả khác nhau khi DB và ứng dụng lệch múi giờ (Neon chạy UTC).
     * Số phiên trong một cửa sổ 24 giờ của một profile là hàng chục đến hàng nghìn, không phải hàng
     * triệu, nên chi phí gom ở tầng ứng dụng là không đáng kể.
     *
     * <p><b>Cửa sổ do caller truyền vào</b> ({@code since}) — bean {@code Clock}, luật {@code D8}.
     */
    @Query("SELECT s.startTime FROM AnalyticsSession s "
            + "WHERE s.profileId = :profileId AND s.startTime >= :since "
            + "ORDER BY s.startTime ASC")
    List<LocalDateTime> findStartTimesByProfileIdSince(@Param("profileId") String profileId,
                                                       @Param("since") LocalDateTime since);
}
