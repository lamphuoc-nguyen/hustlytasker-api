package xyz.hustlytasker.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.entity.LoginAttempt;

import java.time.LocalDateTime;

@Repository
public interface LoginAttemptRepository extends JpaRepository<LoginAttempt, String> {

    /**
     * OC B7 (OPEN_ITEMS N15, Q-OC-7 = c) — trần chung của tài khoản trong cửa sổ khoá. Đếm theo {@code userId}, không theo
     * {@code emailTried}: login nhận cả email lẫn username, đếm theo chuỗi gõ vào thì đổi qua lại là nhân đôi số lượt đoán.
     * Chỉ đếm dòng có {@code failReason} truyền vào (sai mật khẩu) — lượt bị chặn/khoá không được đẩy tài khoản vào khoá tiếp.
     */
    @Query("SELECT COUNT(l) FROM LoginAttempt l WHERE l.userId = :userId AND l.success = false"
            + " AND l.failReason = :failReason AND l.createdAt >= :since")
    long countFailuresSince(@Param("userId") String userId, @Param("failReason") String failReason,
                            @Param("since") LocalDateTime since);

    /** OC B7 — cùng vị ngữ {@link #countFailuresSince}, thu hẹp về một IP: trần theo (tài khoản, IP). */
    @Query("SELECT COUNT(l) FROM LoginAttempt l WHERE l.userId = :userId AND l.ipAddress = :ipAddress AND l.success = false"
            + " AND l.failReason = :failReason AND l.createdAt >= :since")
    long countFailuresFromIpSince(@Param("userId") String userId, @Param("ipAddress") String ipAddress,
                                  @Param("failReason") String failReason, @Param("since") LocalDateTime since);

    /**
     * F16 D5 (cron auth-cleanup, edge #17) — giữ 90 ngày, xoá phần cũ hơn.
     *
     * <p>{@code LoginAttempt} được GHI mỗi lần đăng nhập, thành công hay thất bại, và trước method
     * này <b>không có gì trên đời xoá nó</b>: khoá ngoại {@code LoginAttempt_userId_fkey} là
     * {@code ON DELETE SET NULL} (cố ý khác hai bảng token bên cạnh, vốn CASCADE), nên kể cả xoá
     * User cũng chỉ để lại dòng với {@code userId = NULL} — {@code emailTried} là {@code NOT NULL}
     * nên dòng đó vẫn đọc được. Sweep này là đường DUY NHẤT bảng co lại.
     *
     * <p><b>90 ngày là một lựa chọn CHÍNH SÁCH, không phải ràng buộc kỹ thuật</b>. Từ OC B7 (N15) login đọc bảng này qua
     * {@link #countFailuresSince}/{@link #countFailuresFromIpSince} với cửa sổ 15 phút — retention chỉ cần lớn hơn cửa sổ
     * đó; hạ xuống dưới 15 phút là tắt khoá brute-force.
     */
    @Transactional
    @Modifying
    @Query("DELETE FROM LoginAttempt l WHERE l.createdAt < :cutoff")
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff);
}
