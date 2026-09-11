package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ShareLinkUnlock;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface ShareLinkUnlockRepository extends JpaRepository<ShareLinkUnlock, String> {

    /** Same F08 A7 shape as {@code GuestSessionRepository} — namespaced, not a global tokenHash lookup. */
    Optional<ShareLinkUnlock> findByShareLinkIdAndTokenHash(String shareLinkId, String tokenHash);

    /**
     * F08-5 (vòng review 5) — dọn hàng đã hết hạn. {@code V8__guest_share_extensions.sql} đã tạo sẵn
     * {@code ShareLinkUnlock_expiresAt_idx} kèm lời hứa *"a future cleanup … the same way F06's
     * janitors scan UploadSession.expiresAt"*; đây là phần trả lời cho lời hứa đó.
     *
     * <p>Không có gì để làm từng dòng (không multipart để abort, không service ngoài để gọi) nên đây
     * là một câu DELETE gộp, khác F1/F2 vốn phải tách {@code ReviewUploadJanitorWorker} riêng.
     * {@code @Transactional} nằm ngay trên query đúng khuôn {@code UploadSessionRepository.markAborted}
     * — bài học F04-1: một query {@code @Modifying} gọi từ {@code @Scheduled} mà không có transaction
     * thì ném {@code TransactionRequiredException} và cron chạy "xanh" mà không dọn được dòng nào.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("DELETE FROM ShareLinkUnlock u WHERE u.expiresAt < :now")
    int deleteExpired(@Param("now") LocalDateTime now);

    /**
     * RV F4 ({@code RV-9}) — đổi/gỡ mật khẩu link ⇒ mọi bằng chứng "đã mở khoá" của link đó chết ngay. Hệ cũ làm việc này
     * bằng {@code pv} (password version) trong JWT; Java lưu unlock ở bảng nên xoá hàng là đủ và không cần thêm cột. Bulk
     * DELETE trong transaction của PATCH — cùng khuôn {@link #deleteExpired}.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM ShareLinkUnlock u WHERE u.shareLinkId = :shareLinkId")
    int deleteByShareLinkId(@Param("shareLinkId") String shareLinkId);
}
