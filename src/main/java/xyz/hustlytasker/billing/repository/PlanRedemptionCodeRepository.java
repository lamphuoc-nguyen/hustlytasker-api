package xyz.hustlytasker.billing.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.entity.PlanRedemptionCode;

import java.util.List;
import java.util.Optional;

/** Code không thuộc profile nào cho tới khi được nhập — không phải {@code ProfileScopedEntity}. */
@Repository
public interface PlanRedemptionCodeRepository extends JpaRepository<PlanRedemptionCode, String> {

    Optional<PlanRedemptionCode> findByCode(String code);

    boolean existsByCode(String code);

    List<PlanRedemptionCode> findAllByOrderByCreatedAtDesc(Pageable pageable);

    /**
     * Tiêu MỘT lượt dùng bằng CAS — hai profile nhập cùng code chiến dịch cùng lúc thì lượt cuối chỉ có một
     * bên thắng, không phải cả hai (DB CHECK {@code usedCount <= maxUses} là hàng rào thứ hai). Trả 0 = code hết
     * lượt / đã thu hồi / không tồn tại — service dịch thành một mã lỗi chung (không lộ lý do, chặn dò code).
     */
    @Transactional
    // G (F17): flushAutomatically theo luật N22 — redeemCode gọi CAS này trước khi sửa entity nào, nên hôm nay không có gì
    // để mất; nhưng một caller sau này save() rồi gọi consumeOneUse sẽ mất im lặng như markProcessed đã mất ở Giai đoạn F.
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE PlanRedemptionCode c SET c.usedCount = c.usedCount + 1 "
            + "WHERE c.id = :id AND c.usedCount < c.maxUses AND c.revokedAt IS NULL")
    int consumeOneUse(@Param("id") String id);
}
