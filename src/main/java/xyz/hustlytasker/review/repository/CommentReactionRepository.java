package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.CommentReaction;

import java.util.Collection;
import java.util.List;

/**
 * RV D1/D5. Bảng không có {@code workspaceId} — mọi caller phải đã kiểm quyền qua comment → version → workspace trước khi
 * đưa {@code commentId} vào đây (xem javadoc {@link CommentReaction}).
 */
@Repository
public interface CommentReactionRepository extends JpaRepository<CommentReaction, String> {

    /** D2 — nạp reaction cho cả trang comment bằng một query. */
    List<CommentReaction> findByCommentIdIn(Collection<String> commentIds);

    List<CommentReaction> findByCommentId(String commentId);

    /**
     * D5 — thêm reaction, trùng thì im lặng (class F07 {@code addReaction}: bấm lại cùng emoji không đếm hai). Native
     * {@code ON CONFLICT} trên unique index {@code (commentId, reactorKey, emoji)} — cùng khuôn
     * {@code ShareLinkItemRepository.insertIfAbsentForAsset}, không tra-rồi-ghi.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO "CommentReaction" (id, "commentId", emoji, "userId", "guestSessionId", "reactorKey", "createdAt")
            VALUES (:id, :commentId, :emoji, :userId, :guestSessionId, :reactorKey, now())
            ON CONFLICT ("commentId", "reactorKey", emoji) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") String id,
                       @Param("commentId") String commentId,
                       @Param("emoji") String emoji,
                       @Param("userId") String userId,
                       @Param("guestSessionId") String guestSessionId,
                       @Param("reactorKey") String reactorKey);

    /** D5 — gỡ reaction của chính người gọi. Không có ⇒ 0 dòng, caller coi là no-op. */
    @Transactional
    @Modifying
    @Query("DELETE FROM CommentReaction r WHERE r.commentId = :commentId AND r.reactorKey = :reactorKey AND r.emoji = :emoji")
    int deleteOwn(@Param("commentId") String commentId,
                  @Param("reactorKey") String reactorKey,
                  @Param("emoji") String emoji);
}
