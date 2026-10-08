package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.portal.entity.ClientShareLinkUnlock;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * H7 — kho của {@link ClientShareLinkUnlock}. Hai method, và cả hai đều có caller thật ngay trong lượt
 * này (bài học N15: {@code LoginAttempt} có hai query đọc không ai gọi suốt từ F01).
 */
@Repository
public interface ClientShareLinkUnlockRepository extends JpaRepository<ClientShareLinkUnlock, String> {

    /**
     * <b>Tra theo CẶP (link, tokenHash), không phải tokenHash một mình</b> — đây là F08 A7 và nó không
     * phải hình thức. Một tra cứu toàn cục theo {@code tokenHash} sẽ khiến token mở khoá của link A
     * thoả gate của link B, tức mua một gói rồi mở được cổng của khách khác. F08 Giai đoạn F đã tìm ra
     * đúng lỗ hổng dạng này ở đường guest-identity vì nó chưa từng được test qua HTTP thật;
     * {@code PortalPassphraseIntegrationTest} ghim ca đó cho đường này ngay từ lượt đầu.
     *
     * <p>Không lọc {@code expiresAt} ở đây — caller lọc, cùng khuôn
     * {@code ShareLinkUnlockRepository.findByShareLinkIdAndTokenHash}. Lý do: caller đã cầm
     * {@code Clock} tiêm được (F05 A9), còn một câu query so với {@code CURRENT_TIMESTAMP} thì không
     * test được cửa sổ hết hạn mà không {@code Thread.sleep}.
     */
    Optional<ClientShareLinkUnlock> findByClientShareLinkIdAndTokenHash(String clientShareLinkId, String tokenHash);

    /**
     * Dọn hàng đã hết hạn — gọi từ {@code PortalShareJanitor}.
     *
     * <p>{@code @Transactional} nằm NGAY TRÊN query, không ở vòng gọi: bài học F04-1 — một query
     * {@code @Modifying} gọi từ {@code @Scheduled} mà không có transaction thì ném
     * {@code TransactionRequiredException}, bị nuốt, và cron chạy "xanh" mà không dọn được dòng nào.
     *
     * <p>{@code clearAutomatically = true} an toàn ở đây và chỉ ở đây: caller duy nhất là một cron
     * không giữ entity nào trong persistence context — đúng ranh giới mà N10 vạch ra cho ba method
     * cùng dạng của {@code NotificationRepository}.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("DELETE FROM ClientShareLinkUnlock u WHERE u.expiresAt < :now")
    int deleteExpired(@Param("now") LocalDateTime now);

    /**
     * OC A7 (OPEN_ITEMS N47-11 (b)) — đặt/gỡ mật khẩu link ⇒ mọi unlock của link đó chết ngay, cùng luật {@code RV-9} của
     * link review ({@code ShareLinkUnlockRepository.deleteByShareLinkId}).
     *
     * <p>⚠️ {@code flushAutomatically} nhưng KHÔNG {@code clearAutomatically}, khác bản của review: caller
     * ({@code ClientShareLinkAdminServiceImpl.setClientShareLinkPassphrase}) vừa sửa {@code passphraseHash} trên một entity
     * ĐANG QUẢN LÝ. Clear sẽ tách entity đó khỏi persistence context trước lượt flush cuối ⇒ mật khẩu mới mất im lặng
     * (bản review an toàn vì nó ghi bằng một câu CAS, không qua entity).
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM ClientShareLinkUnlock u WHERE u.clientShareLinkId = :clientShareLinkId")
    int deleteByClientShareLinkId(@Param("clientShareLinkId") String clientShareLinkId);
}
