package xyz.hustlytasker.analytics.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.analytics.entity.UserPresence;

import java.time.LocalDateTime;
import java.util.List;

/**
 * P4 Giai đoạn B — bảng hiện diện, khoá theo {@code userId}.
 *
 * <h2>⚠️ ĐỌC TRƯỚC KHI THÊM BẤT KỲ METHOD NÀO — {@code B2} / {@code P4-4} / {@code N16}</h2>
 * {@code UserPresence} có đúng <b>ba</b> cột ({@code userId}, {@code status}, {@code lastHeartbeat})
 * và <b>không có {@code workspaceId} lẫn {@code profileId}</b>. Nó vì thế không implement
 * {@code WorkspaceScopedEntity}, và {@code WorkspaceScopedRepositoryTest} <b>KHÔNG soi file này</b>.
 * Một câu đọc rò dữ liệu xuyên tenant ở đây sẽ không làm test nào đỏ — lá chắn tự động của dự án có
 * một lỗ đúng hình dạng bảng này, và luật dưới đây là thứ duy nhất đứng thay nó. Cùng hình dạng
 * {@code TaskTag} ({@code P8-6}); {@code N16} vẫn mở.
 *
 * <h2>LUẬT: trục tenant của bảng này là {@code User.profileId}, và nó chỉ tồn tại sau một JOIN</h2>
 * Không có cách nào lọc theo tenant mà chỉ đọc bảng này. Mọi câu đọc trả về <b>nhiều hàng</b> phải
 * {@code JOIN User u ON u.id = p.userId} rồi lọc {@code u.profileId} — xem
 * {@link #findLiveByProfileId}. Một method mới mà không mô tả được trục tenant của nó nằm ở đâu thì
 * <b>không được thêm</b>.
 *
 * <p><b>Đường GHI không cần lọc</b> vì nó không nhận id từ client: {@code save()} luôn được gọi với
 * {@code userId} lấy từ {@code SecurityContext} ({@code B4}, msg#5 của sequence diagram ghi nguyên
 * văn <i>"bỏ qua arg client"</i> — hệ cũ từng lấy id từ tham số client gửi lên và đó là lỗ
 * {@code AUDIT R1 — HIGH fix #16}: bất kỳ ai cũng giả mạo được hiện diện của người khác). Không
 * method nào ở đây được nhận {@code userId} đến thẳng từ thân request.
 */
@Repository
public interface UserPresenceRepository extends JpaRepository<UserPresence, String> {

    /**
     * {@code B7} — bảng "đang online" của MỘT profile, cửa sổ 5 phút.
     *
     * <p><b>Trục tenant:</b> {@code u.profileId = :profileId}, và {@code profileId} do caller truyền
     * vào <b>phải là profile đang active của chính người gọi</b> (đọc từ JWT, không từ thân request)
     * — {@code PresenceServiceImpl.getLivePresence} là nơi kẹp việc đó. Bỏ mệnh đề JOIN này đi thì
     * câu lệnh trở thành "mọi người đang online của MỌI tenant", và không test tự động nào bắt được.
     *
     * <p><b>Cửa sổ 5 phút do caller truyền vào</b> ({@code since}) chứ không tính trong câu query:
     * mọi thứ phụ thuộc thời gian của repo này phải đọc bean {@code Clock} ({@code D8}), nếu không
     * thì không test được cửa sổ mà không {@code Thread.sleep}. {@code CURRENT_TIMESTAMP} trong JPQL
     * sẽ lấy giờ của DB và làm đúng điều đó thành bất khả thi.
     *
     * <p><b>Hàng quá 5 phút chỉ bị LỌC, không bị đổi trạng thái</b> — xem {@code B8} và javadoc
     * {@code UserPresence}. Câu này không ghi, không có tác dụng phụ.
     *
     * <p>Thứ tự {@code lastHeartbeat DESC} là của hệ cũ (người vừa hoạt động nằm trên đầu).
     */
    @Query("SELECT p.userId AS userId, u.username AS username, u.nickname AS nickname, "
            + "u.avatarUrl AS avatarUrl, u.role AS role, p.status AS status, "
            + "p.lastHeartbeat AS lastHeartbeat "
            + "FROM UserPresence p JOIN User u ON u.id = p.userId "
            + "WHERE u.profileId = :profileId AND p.lastHeartbeat >= :since "
            + "ORDER BY p.lastHeartbeat DESC")
    List<LivePresenceProjection> findLiveByProfileId(@Param("profileId") String profileId,
                                                     @Param("since") LocalDateTime since);
}
