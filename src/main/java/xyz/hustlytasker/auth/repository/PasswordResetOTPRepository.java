package xyz.hustlytasker.auth.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.entity.PasswordResetOTP;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface PasswordResetOTPRepository extends JpaRepository<PasswordResetOTP, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PasswordResetOTP p WHERE p.email = :email AND p.consumedAt IS NULL AND p.invalidatedAt IS NULL AND p.expiresAt > :now ORDER BY p.createdAt DESC LIMIT 1")
    Optional<PasswordResetOTP> findLatestActiveOtpForUpdate(@Param("email") String email, @Param("now") LocalDateTime now);

    @Modifying
    @Query("UPDATE PasswordResetOTP p SET p.invalidatedAt = :now WHERE p.email = :email AND p.consumedAt IS NULL AND p.invalidatedAt IS NULL")
    void invalidateAllActiveForEmail(@Param("email") String email, @Param("now") LocalDateTime now);

    /**
     * F16 D5 (cron auth-cleanup, edge #16) — "deleteMany expired consumed 7d", đúng hai vế diagram vẽ.
     *
     * <p>{@code expiresAt < now} dọn mã đã chết vì hạn; {@code consumedAt < now - 7d} giữ mã ĐÃ DÙNG
     * thêm 7 ngày sau khi dùng — cửa sổ pháp y cho câu hỏi "ai đã đặt lại mật khẩu tài khoản này và
     * lúc nào". Vế thứ hai thực tế là tập con của vế thứ nhất (mã sống 10 phút), nên nó tồn tại như
     * một tuyên bố chính sách chứ không phải để mở rộng tập bị xoá; giữ nguyên vì diagram vẽ nó.
     *
     * <p>{@code invalidatedAt} — cột diagram KHÔNG vẽ — cố ý không có vế riêng: một mã bị vô hiệu
     * (do người dùng xin mã mới) vẫn giữ {@code expiresAt} cũ và rơi vào vế thứ nhất trong vòng 10
     * phút. Thêm vị ngữ ở đây là phát minh chính sách lưu trữ mà không ai quyết định.
     */
    @Transactional
    @Modifying
    @Query("DELETE FROM PasswordResetOTP p WHERE p.expiresAt < :now OR p.consumedAt < :consumedBefore")
    int deleteExpiredOrConsumedBefore(@Param("now") LocalDateTime now,
                                      @Param("consumedBefore") LocalDateTime consumedBefore);
}
