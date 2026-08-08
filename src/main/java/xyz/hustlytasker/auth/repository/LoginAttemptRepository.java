package xyz.hustlytasker.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.auth.entity.LoginAttempt;

import java.time.LocalDateTime;

@Repository
public interface LoginAttemptRepository extends JpaRepository<LoginAttempt, String> {

    @Query("SELECT COUNT(l) FROM LoginAttempt l WHERE l.emailTried = :email AND l.success = false AND l.createdAt >= :since")
    long countRecentFailedAttemptsByEmail(@Param("email") String email, @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(l) FROM LoginAttempt l WHERE l.ipAddress = :ipAddress AND l.createdAt >= :since")
    long countAttemptsByIpSince(@Param("ipAddress") String ipAddress, @Param("since") LocalDateTime since);
}
