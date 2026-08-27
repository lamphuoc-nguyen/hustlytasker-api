package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.UploadSession;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * {@link UploadSession} không implement {@code WorkspaceScopedEntity} vì bảng không có cột
 * {@code workspaceId} — nghĩa là {@code WorkspaceScopedRepositoryTest} KHÔNG canh repository này.
 * Trách nhiệm chống IDOR nằm hoàn toàn ở tầng service: mọi đường vào phải nạp
 * {@code ReviewVersion} của session rồi verify {@code workspaceId} của version đó.
 */
@Repository
public interface UploadSessionRepository extends JpaRepository<UploadSession, String> {

    /** Khớp unique index {@code UploadSession_idempotencyKey_key} — key đã được service hoá theo userId. */
    Optional<UploadSession> findByIdempotencyKey(String idempotencyKey);

    Optional<UploadSession> findByVersionId(String versionId);

    /**
     * Janitor F1 (edge8): session quá hạn mà chưa complete cũng chưa abort. Chỉ lấy id để không kéo
     * cả bảng vào bộ nhớ khi tồn đọng nhiều.
     */
    @Query("""
            SELECT s FROM UploadSession s
             WHERE s.expiresAt < :now
               AND s.completedAt IS NULL
               AND s.abortedAt IS NULL
            """)
    List<UploadSession> findExpiredInflight(@Param("now") LocalDateTime now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE UploadSession s SET s.completedAt = :completedAt WHERE s.id = :id AND s.completedAt IS NULL")
    int markCompleted(@Param("id") String id, @Param("completedAt") LocalDateTime completedAt);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE UploadSession s SET s.abortedAt = :abortedAt WHERE s.id = :id AND s.abortedAt IS NULL")
    int markAborted(@Param("id") String id, @Param("abortedAt") LocalDateTime abortedAt);
}
