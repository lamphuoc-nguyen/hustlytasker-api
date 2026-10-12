package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.GuestSubscription;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface GuestSubscriptionRepository extends JpaRepository<GuestSubscription, String> {

    /**
     * F08 D1 msg#49 — chèn một đăng ký ĐANG CHỜ XÁC MINH, native vì {@code ON CONFLICT DO NOTHING}
     * không có tương đương trong JPQL.
     *
     * <p>Ba việc mà một câu lệnh này làm cùng lúc, và là lý do nó KHÔNG được thay bằng
     * "đọc rồi ghi nếu chưa có":
     * <ol>
     *   <li><b>Không nhân bản</b> khi khách bấm quyết định lần thứ hai — UNIQUE {@code (email, assetId)}.</li>
     *   <li><b>Không âm thầm mở lại</b> một đăng ký khách đã tự huỷ: dòng cũ có
     *       {@code unsubscribedAt} vẫn nằm đó và conflict rơi vào {@code DO NOTHING}, chứ không bị
     *       ghi đè. Đây là vế quan trọng nhất — làm sai chỗ này là gửi email cho người đã nói không.</li>
     *   <li><b>Không thua race</b> hai request song song, vì trọng tài là chính UNIQUE index chứ
     *       không phải khoảng thời gian giữa SELECT và INSERT.</li>
     * </ol>
     *
     * <p>{@code verifiedAt} cố ý KHÔNG nằm trong danh sách cột: dòng sinh ra ở đây luôn là pending,
     * và chỉ {@code verifyGuestPin} mới được đóng dấu (A12). {@code updatedAt} phải truyền tay vì
     * native query đi vòng qua Hibernate nên {@code @LastModifiedDate} của {@code BaseEntity} không
     * chạy.
     *
     * @return 1 nếu đã tạo dòng mới, 0 nếu đã có sẵn (dù pending, đã verify hay đã huỷ)
     */
    @Modifying
    @Query(value = """
            INSERT INTO public."GuestSubscription"
                (id, email, "assetId", "shareLinkId", "guestSessionId", "unsubscribeToken", "createdAt", "updatedAt")
            VALUES
                (:id, :email, :assetId, :shareLinkId, :guestSessionId, :unsubscribeToken, :now, :now)
            ON CONFLICT (email, "assetId") DO NOTHING
            """, nativeQuery = true)
    int insertPendingIfAbsent(@Param("id") String id,
                              @Param("email") String email,
                              @Param("assetId") String assetId,
                              @Param("shareLinkId") String shareLinkId,
                              @Param("guestSessionId") String guestSessionId,
                              @Param("unsubscribeToken") String unsubscribeToken,
                              @Param("now") LocalDateTime now);

    Optional<GuestSubscription> findByEmailAndAssetId(String email, String assetId);

    /**
     * W5 review fix — D3 for a whole task: closes every still-open subscription (pending or verified) of {@code email} on
     * the cuts of {@code taskId}. A client message about the task reaches a person once for all its cuts, with ONE
     * unsubscribe link; clicking it must stop the next message too, not just the cut whose token it carried. Never
     * reopens anything: only rows with {@code unsubscribedAt} NULL are written (invariant 3).
     *
     * @return the rows closed
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE public."GuestSubscription"
               SET "unsubscribedAt" = :now, "updatedAt" = :now
             WHERE email = :email
               AND "unsubscribedAt" IS NULL
               AND "assetId" IN (SELECT a.id FROM public."ReviewAsset" a
                                  WHERE a."taskId" = :taskId AND a."workspaceId" = :workspaceId)
            """, nativeQuery = true)
    int unsubscribeEveryCutOfTask(@Param("email") String email,
                                  @Param("taskId") String taskId,
                                  @Param("workspaceId") String workspaceId,
                                  @Param("now") LocalDateTime now);

    Optional<GuestSubscription> findByUnsubscribeToken(String unsubscribeToken);

    /**
     * F08 D4 / A11 — <b>tập DUY NHẤT được phép nhận email</b>: đã xác minh và chưa huỷ. Khách chỉ mới
     * để lại {@code GuestSession} (nhập tên+email để bình luận) KHÔNG có mặt ở đây, và đó là điểm
     * mấu chốt của A11 — đọc {@code GuestSession} thay cho bảng này là biến một lần gõ email thành
     * một sự đồng ý nhận thư.
     *
     * <p>Điều kiện khớp ĐÚNG {@code guest_subscription_active_recipients_idx} của {@code V10} (index
     * một phần trên {@code assetId}). Đổi mệnh đề WHERE ở đây thì phải đổi cả index kia, nếu không
     * câu truy vấn nóng nhất của bảng lặng lẽ rơi khỏi index.
     */
    @Query("""
            SELECT gs FROM GuestSubscription gs
            WHERE gs.assetId = :assetId
              AND gs.verifiedAt IS NOT NULL
              AND gs.unsubscribedAt IS NULL
            """)
    List<GuestSubscription> findActiveRecipients(@Param("assetId") String assetId);

    /**
     * F08 D2 — đóng dấu {@code verifiedAt} cho MỌI đăng ký đang chờ của email này trên link này.
     *
     * <p>Vì sao "mọi", không phải "một": mã PIN chứng minh một điều duy nhất — người cầm nó đọc được
     * hộp thư đó. Một link chia sẻ có thể chứa nhiều asset, và khách duyệt lần lượt từng cái sẽ tạo
     * nhiều dòng pending trước khi kịp nhập mã. Bắt họ nhập lại mã cho từng asset không tăng thêm
     * chút an toàn nào (cùng một email, cùng một link, cùng một bằng chứng) mà chỉ tạo ra một hàng
     * rào vô nghĩa.
     *
     * <p>Phạm vi CHẶN ở {@code shareLinkId}: mã của link này KHÔNG đóng dấu cho đăng ký sinh ra từ
     * link khác — cùng nguyên tắc namespacing của A7 ({@code findByShareLinkIdAndTokenHash}).
     *
     * <p>{@code unsubscribedAt IS NULL} trong WHERE: một dòng khách đã huỷ thì không được sống lại
     * chỉ vì họ nhập đúng một mã PIN mới.
     */
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE GuestSubscription gs
               SET gs.verifiedAt = :now, gs.verifyIp = :verifyIp, gs.updatedAt = :now
             WHERE gs.email = :email
               AND gs.shareLinkId = :shareLinkId
               AND gs.verifiedAt IS NULL
               AND gs.unsubscribedAt IS NULL
            """)
    int markVerified(@Param("email") String email,
                     @Param("shareLinkId") String shareLinkId,
                     @Param("verifyIp") String verifyIp,
                     @Param("now") LocalDateTime now);
}
