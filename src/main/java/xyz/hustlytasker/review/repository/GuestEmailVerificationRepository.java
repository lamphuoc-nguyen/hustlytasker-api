package xyz.hustlytasker.review.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.GuestEmailVerification;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface GuestEmailVerificationRepository extends JpaRepository<GuestEmailVerification, String> {

    /**
     * F08 D2 — mã còn sống mới nhất của {@code (email, shareLinkId)}, khoá bi quan.
     *
     * <p>Khuôn lấy nguyên từ {@code PasswordResetOTPRepository.findLatestActiveOtpForUpdate} của F01,
     * kể cả {@code PESSIMISTIC_WRITE}: bộ đếm {@code attempts} chỉ có ý nghĩa nếu hai request nhập mã
     * song song không cùng đọc được giá trị cũ rồi cùng ghi đè +1 — khoá hàng là thứ biến "5 lần thử"
     * thành 5 lần thật, không phải một con số trang trí.
     *
     * <p>Khác F01 một chỗ: bảng này KHÔNG có cột {@code invalidatedAt} (schema di sản, V1:755), nên
     * "vô hiệu hoá" phải mượn {@code consumedAt} — xem {@link #consumeAllActive}.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT v FROM GuestEmailVerification v
             WHERE v.email = :email
               AND v.shareLinkId = :shareLinkId
               AND v.consumedAt IS NULL
               AND v.expiresAt > :now
             ORDER BY v.createdAt DESC
             LIMIT 1
            """)
    Optional<GuestEmailVerification> findLatestActiveForUpdate(@Param("email") String email,
                                                               @Param("shareLinkId") String shareLinkId,
                                                               @Param("now") LocalDateTime now);

    /**
     * F08 D2 — giết mọi mã còn sống của cặp này trước khi phát mã mới, để "mã mới nhất" luôn là mã
     * DUY NHẤT dùng được. Không có bước này thì xin 5 lần mã là có 5 mã cùng hiệu lực, tức nhân năm
     * số lần đoán mà cap {@code attempts} vẫn báo cáo là 5.
     *
     * <p>Dùng {@code consumedAt} làm dấu vô hiệu hoá vì bảng di sản không có {@code invalidatedAt}
     * (F01 có cả hai). Hệ quả phải biết khi đọc dữ liệu: {@code consumedAt != null} ở bảng này nghĩa
     * là "không dùng được nữa", KHÔNG chứng minh là "khách đã nhập đúng mã".
     */
    @Modifying
    @Query("""
            UPDATE GuestEmailVerification v
               SET v.consumedAt = :now
             WHERE v.email = :email
               AND v.shareLinkId = :shareLinkId
               AND v.consumedAt IS NULL
            """)
    int consumeAllActive(@Param("email") String email,
                         @Param("shareLinkId") String shareLinkId,
                         @Param("now") LocalDateTime now);
}
