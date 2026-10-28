package xyz.hustlytasker.billing.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.common.repository.CrossProfileQuery;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Trục tenant là {@code profileId} (D13): mọi query nhiều dòng ở đây hoặc lọc theo profile, hoặc mang
 * {@link CrossProfileQuery} vì nó là sweep toàn hệ thống — đúng hai loại, không có loại thứ ba.
 */
@Repository
public interface PlanSubscriptionRepository extends JpaRepository<PlanSubscription, String> {

    /** H24: các thuê bao đã tới mốc thôi giữ quyền gói cũ — cron (b) dọn, không chờ webhook. */
    @CrossProfileQuery("Cron (b) của BillingJanitor quét TOÀN HỆ THỐNG theo mốc effectivePlanFrom để cắt quyền "
            + "gói cũ sau một lượt xuống gói (H24) — không có profile nào để lọc theo, và cũng không được lọc: "
            + "bỏ sót một thuê bao nghĩa là khách đó giữ quyền gói cao vĩnh viễn mà không trả tiền.")
    List<PlanSubscription> findByEffectivePlanFromBefore(LocalDateTime now);


    Optional<PlanSubscription> findByOwnerProfileId(String ownerProfileId);

    Optional<PlanSubscription> findByPaddleSubscriptionId(String paddleSubscriptionId);

    // ---- N72 (E2E_BILLING_FIX_CHECKLIST B2/B2b) — khoá tuần tự theo thuê bao ----------------------------------------
    //
    // Mọi đường GHI thuê bao (webhook + request người dùng/admin) nạp dòng bằng một trong ba câu này: SELECT … FOR UPDATE
    // ⇒ hai lượt ghi cùng thuê bao chờ nhau thay vì cùng đọc một @Version rồi một bên ném OptimisticLock (webhook kẹt chờ
    // sweep, request người dùng ăn 500). Phải là lần NẠP ĐẦU TIÊN trong transaction: dòng đã nằm trong persistence context
    // thì Hibernate trả lại bản cũ dù có khoá. Postgres READ COMMITTED: lượt chờ được khoá rồi đọc bản đã commit mới nhất.

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from PlanSubscription s where s.id = :id")
    Optional<PlanSubscription> findByIdForUpdate(@Param("id") String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from PlanSubscription s where s.paddleSubscriptionId = :paddleSubscriptionId")
    Optional<PlanSubscription> findByPaddleSubscriptionIdForUpdate(@Param("paddleSubscriptionId") String paddleSubscriptionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from PlanSubscription s where s.ownerProfileId = :ownerProfileId")
    Optional<PlanSubscription> findByOwnerProfileIdForUpdate(@Param("ownerProfileId") String ownerProfileId);

    /**
     * Gói mà một profile ĐANG DÙNG — đi qua pool (Q-A2-3), nên profile sở hữu lẫn profile thành viên đều ra
     * cùng một câu. Đây là câu mà mọi gate ở Giai đoạn E gọi; {@code findByOwnerProfileId} chỉ dành cho luồng
     * quản trị gói (checkout, huỷ, gắn thành viên) — thao tác chỉ chủ gói mới được làm.
     */
    @Query("SELECT s FROM PlanSubscription s, PlanSubscriptionMember m "
            + "WHERE m.subscriptionId = s.id AND m.profileId = :profileId")
    Optional<PlanSubscription> findByMemberProfileId(@Param("profileId") String profileId);

    // ---- Sweep / cron (Giai đoạn D) — toàn hệ thống, có chủ ý ------------------------------------

    /** BG4 (D-BG-5) — nạp các thuê bao mà {@code findAllForRetentionSweep} trỏ tới, một câu thay vì N. */
    @CrossProfileQuery("Sweep retention theo gói: id lấy từ bảng thành viên pool (đã quét toàn hệ thống, có lý do ở đó).")
    @Query("select s from PlanSubscription s where s.id in :ids")
    List<PlanSubscription> findAllByIdIn(@Param("ids") Collection<String> ids);

    @CrossProfileQuery("Cron hết hạn dùng thử quét TOÀN HỆ THỐNG theo (status, trialEndsAt) — không có "
            + "profile nào là chủ của một lượt quét; kết quả chỉ được dùng để chuyển trạng thái, không trả ra API.")
    List<PlanSubscription> findByStatusAndTrialEndsAtBefore(SubscriptionStatus status, LocalDateTime before,
                                                             Pageable pageable);

    @CrossProfileQuery("Cron hết kỳ / hết GRACE quét TOÀN HỆ THỐNG theo (status, currentPeriodEnd) — cùng lý do "
            + "với findByStatusAndTrialEndsAtBefore.")
    List<PlanSubscription> findByStatusInAndCurrentPeriodEndBefore(Collection<SubscriptionStatus> statuses,
                                                                    LocalDateTime before, Pageable pageable);

    @CrossProfileQuery("Sweep đối soát D8 so MỌI thuê bao có id bên Paddle với Paddle — toàn hệ thống, chỉ ghi "
            + "WARN, không trả ra API và không tự sửa.")
    List<PlanSubscription> findByPaddleSubscriptionIdIsNotNull(Pageable pageable);
}
