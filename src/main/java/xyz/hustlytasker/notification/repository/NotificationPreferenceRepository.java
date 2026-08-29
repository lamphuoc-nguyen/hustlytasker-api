package xyz.hustlytasker.notification.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.notification.entity.NotificationPreference;

import java.util.List;
import java.util.Optional;

/**
 * F12 Giai đoạn B — bảng {@code NotificationPreference} có sẵn từ baseline nhưng chưa từng có code Java nào
 * chạm vào; đây là repository đầu tiên.
 *
 * <p>{@link NotificationPreference} không implements {@code WorkspaceScopedEntity} (preference thuộc một
 * NGƯỜI), nên {@code WorkspaceScopedRepositoryTest} bỏ qua repository này theo bộ lọc cấu trúc của nó.
 */
@Repository
public interface NotificationPreferenceRepository extends JpaRepository<NotificationPreference, String> {

    /**
     * UNIQUE {@code userId} ở DB đảm bảo tối đa một dòng. Rỗng KHÔNG có nghĩa là "user này đã tắt email" —
     * nghĩa là user chưa từng đụng vào trang cài đặt, và mặc định lúc đó là default của schema
     * ({@code emailEnabled = true}, {@code REALTIME}, không giờ im lặng). Xem javadoc
     * {@link NotificationPreference}.
     */
    Optional<NotificationPreference> findByUserId(String userId);

    /**
     * msg#62 — người nhận của một lượt cron digest. <b>CẢ HAI vế đều bắt buộc.</b> Lọc riêng
     * {@code emailDigestMode} là bỏ sót vế {@code emailEnabled = true}, và hậu quả rất cụ thể: một người
     * bấm link huỷ đăng ký ở msg#71 (chỉ đặt {@code emailEnabled = false}, KHÔNG đụng
     * {@code emailDigestMode}) sẽ vẫn nhận digest mỗi giờ. Đây là chỗ duy nhất hai luồng vốn tách biệt
     * (huỷ đăng ký ở cụm 4 và digest ở cụm 4) dính vào nhau.
     *
     * <p>Trả về toàn bộ danh sách chứ không phân trang: đây là những người CHỦ ĐỘNG chọn digest, không phải
     * toàn bộ user — nếu một ngày con số đó lớn tới mức phải phân trang thì việc phải sửa là kiến trúc của
     * lượt quét, không phải thêm một {@code Pageable} vào đây.
     */
    @Query("select p from NotificationPreference p " +
            "where p.emailDigestMode = :mode and p.emailEnabled = true")
    List<NotificationPreference> findDigestSubscribers(@Param("mode") String mode);
}
