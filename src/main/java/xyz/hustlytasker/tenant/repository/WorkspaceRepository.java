package xyz.hustlytasker.tenant.repository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public interface WorkspaceRepository extends JpaRepository<Workspace, String> {

    List<Workspace> findByProfileIdAndStatus(String profileId, WorkspaceStatus status);

    List<Workspace> findByProfileIdAndStatusOrderByCreatedAtDesc(String profileId, WorkspaceStatus status);

    // F2: quét workspace đã hết cửa sổ khôi phục 30 ngày để hard-delete.
    List<Workspace> findByStatusAndHardDeleteAfterBefore(WorkspaceStatus status, LocalDateTime time);

    /** AF A1.5 (D-AF-3): mọi workspace CHƯA XOÁ CỨNG của các profile (ACTIVE + SUSPENDED + SOFT_DELETED) — hard-delete xoá hàng. */
    List<Workspace> findByProfileIdIn(Collection<String> profileIds);

    /**
     * P6 `C11` (2026-09-05) — cascade trạng thái khi Profile vào/ra thùng rác.
     *
     * <p>Một câu {@code UPDATE} cho cả Profile: số workspace mỗi profile có trần 10/người
     * ({@code WorkspaceLimitGuard}) nhưng nhiều người sở hữu thì không có trần chung, nên đọc-sửa-ghi
     * từng entity sẽ sinh đúng ngần ấy câu UPDATE cho một thao tác vốn là một quyết định duy nhất.
     *
     * <p><b>{@code :from} tường minh, không phải "mọi status"</b> — đây là toàn bộ lý do phương án này
     * chạy được mà không cần thêm cột nào:
     * <ul>
     *   <li>xoá Profile: {@code ACTIVE → SUSPENDED}. Workspace mà người dùng <b>tự tay</b> bỏ vào thùng
     *       rác đang ở {@code SOFT_DELETED} nên <b>không bị đụng tới</b> — chúng giữ nguyên
     *       {@code deletedAt}/{@code hardDeleteAfter} và cửa sổ 30 ngày của riêng chúng.</li>
     *   <li>khôi phục Profile: {@code SUSPENDED → ACTIVE}. Đúng những hàng lượt xoá đã hạ xuống, không
     *       kéo nhầm workspace vốn đã nằm trong thùng rác từ trước.</li>
     * </ul>
     *
     * <p>⚠️ <b>Vì sao KHÔNG dùng {@code SOFT_DELETED} cho cascade</b> — đây là chỗ dễ chọn sai nhất:
     * {@code hardDeleteExpiredWorkspaces} quét {@code findByStatusAndHardDeleteAfterBefore(SOFT_DELETED,
     * now)} và cron {@code 0 0 3 * * *} <b>đang chạy thật</b>. Hạ workspace xuống {@code SOFT_DELETED} sẽ
     * lặng lẽ hẹn giờ <b>xoá vĩnh viễn</b> toàn bộ dữ liệu của một Profile chỉ mới bị xoá MỀM — trong khi
     * chính Profile đó không có cron xoá cứng nào ({@code Q-P6-1} = (a)). {@code SUSPENDED} nằm ngoài
     * tầm quét đó, và đó là điểm khác biệt quan trọng nhất giữa hai giá trị.
     *
     * <p>🔴 <b>{@code flushAutomatically = true} là BẮT BUỘC ở đây, không phải trang trí</b> — thiếu nó
     * là một lỗi mất dữ liệu IM LẶNG, và nó đã xảy ra thật khi mục C11 được viết lần đầu (2026-09-05,
     * {@code P6-23}). Caller sửa entity {@code Profile} rồi gọi câu này; {@code clearAutomatically}
     * {@code em.clear()} <b>sau</b> khi query chạy, gỡ {@code Profile} đang dirty ra khỏi persistence
     * context <b>trước</b> khi Hibernate kịp flush ⇒ lệnh {@code UPDATE Profile} biến mất, không exception,
     * không log. Kết quả: workspace bị SUSPENDED trong khi Profile vẫn {@code ACTIVE}. Mười test đỏ cùng
     * lúc mới lộ ra. {@code flushAutomatically} đẩy các thay đổi đang treo xuống DB TRƯỚC khi query chạy.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Workspace w SET w.status = :to WHERE w.profileId = :profileId AND w.status = :from")
    int cascadeStatusForProfile(@Param("profileId") String profileId,
                                @Param("from") WorkspaceStatus from,
                                @Param("to") WorkspaceStatus to);
}
