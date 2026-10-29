package xyz.hustlytasker.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.common.repository.CrossProfileQuery;

import java.util.List;
import java.util.Optional;

@Repository
public interface PlanSubscriptionMemberRepository extends JpaRepository<PlanSubscriptionMember, String> {

    Optional<PlanSubscriptionMember> findByProfileId(String profileId);

    boolean existsByProfileId(String profileId);

    /** Đếm thành viên pool để kiểm trần 1/3/5 lúc gắn — {@code count}, không load list rồi {@code .size()}. */
    long countBySubscriptionId(String subscriptionId);

    @CrossProfileQuery("Liệt kê thành viên của MỘT pool theo subscriptionId — chủ gói (đã verify OWNER trên "
            + "ownerProfileId ở service) xem các profile đang dùng chung gói của mình; subscriptionId là khoá "
            + "của pool, tức đã hẹp hơn một profile.")
    List<PlanSubscriptionMember> findBySubscriptionIdOrderByAddedAtAsc(String subscriptionId);

    long deleteBySubscriptionIdAndProfileId(String subscriptionId, String profileId);

    /**
     * N82 (đợt rà SQL 2026-10-29) — {@code pg_advisory_xact_lock} của một cổng trần trên một pool: tự giải phóng khi transaction
     * của caller commit/rollback. 64-bit ({@code hashtextextended}) để không chung namespace 32-bit với các khoá {@code hashtext}
     * khác của dự án. Key: {@code QuotaServiceImpl#lock}.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))", nativeQuery = true)
    void acquireQuotaLock(@Param("key") String key);

    /**
     * BG4 (D-BG-5) — sweep retention đọc MỌI thành viên pool một lượt để suy cửa sổ theo profile; bảng nhỏ (một hàng
     * mỗi profile có gói), chạy một lần mỗi đêm, kết quả không ra API.
     */
    @CrossProfileQuery("Sweep retention theo gói quét TOÀN HỆ THỐNG — không có profile nào là chủ của một lượt quét; "
            + "kết quả chỉ dùng để tính cửa sổ purge, không trả ra API.")
    @Query("select m from PlanSubscriptionMember m")
    List<PlanSubscriptionMember> findAllForRetentionSweep();
}
