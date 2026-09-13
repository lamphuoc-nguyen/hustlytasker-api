package xyz.hustlytasker.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.entity.PlanTrialGrant;

/** AF A1.7 — chỉ tra theo khoá chính {@code userId} ({@code existsById}/{@code findById}); không có query nhiều dòng. */
@Repository
public interface PlanTrialGrantRepository extends JpaRepository<PlanTrialGrant, String> {

    /**
     * Hàng rào race thật của "một lần / người". KHÔNG dùng {@code save()}: id tự gán ⇒ JPA {@code merge} ⇒ UPDATE dòng cũ,
     * không bao giờ vi phạm PK (phá thử 2026-09-13 lộ ra: bỏ pre-check thì lần thử thứ hai vẫn 200). INSERT native
     * {@code ON CONFLICT DO NOTHING} trả 0 dòng cho người thua — cùng khuôn {@code CommentAttachmentRepository.insertIfUnclaimed}.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO "PlanTrialGrant" ("userId", "profileId", "subscriptionId", "grantedAt")
            VALUES (:userId, :profileId, :subscriptionId, :grantedAt)
            ON CONFLICT ("userId") DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("userId") String userId,
                       @Param("profileId") String profileId,
                       @Param("subscriptionId") String subscriptionId,
                       @Param("grantedAt") java.time.LocalDateTime grantedAt);
}
