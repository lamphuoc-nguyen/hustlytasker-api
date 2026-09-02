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

    @Query("SELECT COUNT(l) FROM LoginAttempt l WHERE l.emailTried = :email AND l.success = false AND l.createdAt >= :since")
    long countRecentFailedAttemptsByEmail(@Param("email") String email, @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(l) FROM LoginAttempt l WHERE l.ipAddress = :ipAddress AND l.createdAt >= :since")
    long countAttemptsByIpSince(@Param("ipAddress") String ipAddress, @Param("since") LocalDateTime since);

    /**
     * F16 D5 (cron auth-cleanup, edge #17) — giữ 90 ngày, xoá phần cũ hơn.
     *
     * <p>{@code LoginAttempt} được GHI mỗi lần đăng nhập, thành công hay thất bại, và trước method
     * này <b>không có gì trên đời xoá nó</b>: khoá ngoại {@code LoginAttempt_userId_fkey} là
     * {@code ON DELETE SET NULL} (cố ý khác hai bảng token bên cạnh, vốn CASCADE), nên kể cả xoá
     * User cũng chỉ để lại dòng với {@code userId = NULL} — {@code emailTried} là {@code NOT NULL}
     * nên dòng đó vẫn đọc được. Sweep này là đường DUY NHẤT bảng co lại.
     *
     * <p><b>90 ngày là một lựa chọn CHÍNH SÁCH, không phải ràng buộc kỹ thuật</b> — và hiện tại nó
     * hoàn toàn tự do: hai query đọc của repository này ({@link #countRecentFailedAttemptsByEmail},
     * {@link #countAttemptsByIpSince}) <b>chưa có caller nào</b> trong toàn bộ cây (OPEN_ITEMS N15),
     * nên không logic nào phụ thuộc vào việc dòng cũ còn nằm đó. Ngày N15 được nối dây, cửa sổ khoá
     * (phút/giờ) sẽ nhỏ hơn 90 ngày rất nhiều, nên con số này vẫn an toàn — nhưng phải đọc lại lúc đó.
     */
    @Transactional
    @Modifying
    @Query("DELETE FROM LoginAttempt l WHERE l.createdAt < :cutoff")
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff);
}
