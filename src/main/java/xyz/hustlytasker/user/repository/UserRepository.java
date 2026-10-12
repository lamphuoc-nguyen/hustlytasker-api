package xyz.hustlytasker.user.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, String> {

    Optional<User> findByUsername(String username);

    Optional<User> findByGoogleId(String googleId);

    boolean existsByUsername(String username);

    // ---- QA VQ-35 — e-mail look-ups ------------------------------------------------------------------------------------
    // One account per address, case-insensitively (V78 unique index on lower(email)). Look-ups ignore case and surrounding
    // spaces, and stay DETERMINISTIC where a database already holds duplicates (V78 then skips the index): the row stored exactly
    // as the normalised address first, then the oldest account. Before, `Optional findByEmail` threw
    // IncorrectResultSizeDataAccessException on two matches — a 500 on every login, reset and Google sign-in of that address.

    @Query("SELECT u FROM User u WHERE lower(u.email) = :email "
            + "ORDER BY CASE WHEN u.email = :email THEN 0 ELSE 1 END, u.createdAt ASC, u.id ASC")
    List<User> findByNormalizedEmailOrdered(@Param("email") String normalizedEmail, Pageable pageable);

    default Optional<User> findByEmail(String email) {
        String normalized = User.normalizeEmail(email);
        if (normalized == null) {
            return Optional.empty();
        }
        return findByNormalizedEmailOrdered(normalized, PageRequest.of(0, 1)).stream().findFirst();
    }

    default boolean existsByEmail(String email) {
        return findByEmail(email).isPresent();
    }

    /** Workspace invitations ("email or username"): an e-mail match wins over a username match, then the same order as above. */
    @Query("SELECT u FROM User u WHERE lower(u.email) = :identifier OR u.username = :identifier "
            + "ORDER BY CASE WHEN lower(u.email) = :identifier THEN 0 ELSE 1 END, "
            + "CASE WHEN u.email = :identifier THEN 0 ELSE 1 END, u.createdAt ASC, u.id ASC")
    List<User> findByEmailOrUsernameOrdered(@Param("identifier") String identifier, Pageable pageable);

    default Optional<User> findByEmailOrUsername(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Optional.empty();
        }
        return findByEmailOrUsernameOrdered(identifier.trim().toLowerCase(java.util.Locale.ROOT), PageRequest.of(0, 1))
                .stream().findFirst();
    }

    // ---- AF Giai đoạn E — quản trị user của ADMIN hệ thống -------------------------------------------------------------

    /**
     * {@code pattern} đã hạ chữ thường, escape {@code \ % _} và bọc {@code %} ở service ({@code UserAdminServiceImpl}) —
     * {@code ESCAPE '\'} ở đây là nửa còn lại của hợp đồng đó. {@code displayName} NULL chỉ làm vế của nó không khớp.
     */
    @Query("SELECT u FROM User u WHERE lower(u.email) LIKE :pattern ESCAPE '\\' "
            + "OR lower(u.username) LIKE :pattern ESCAPE '\\' OR lower(u.displayName) LIKE :pattern ESCAPE '\\'")
    Page<User> searchForAdmin(@Param("pattern") String pattern, Pageable pageable);

    @Query("SELECT u FROM User u WHERE u.role = :role AND (lower(u.email) LIKE :pattern ESCAPE '\\' "
            + "OR lower(u.username) LIKE :pattern ESCAPE '\\' OR lower(u.displayName) LIKE :pattern ESCAPE '\\')")
    Page<User> searchForAdminByRole(@Param("pattern") String pattern, @Param("role") UserRole role, Pageable pageable);

    /**
     * D-AF-19 — khoá trong MỘT lệnh: nhớ role gốc, đổi sang LOCKED, bump {@code sessionVersion}. Điều kiện loại LOCKED (lượt khoá
     * thứ hai không được ghi đè {@code roleBeforeLock} bằng LOCKED) và ADMIN (1345). Đếm 0 ⇒ caller đọc lại để phân loại.
     * {@code clearAutomatically}: bản {@code User} nào đang nằm trong persistence context đều đã cũ sau lệnh này.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "UPDATE \"User\" SET \"roleBeforeLock\" = role, role = 'LOCKED', \"sessionVersion\" = \"sessionVersion\" + 1, "
            + "\"updatedAt\" = :now WHERE id = :id AND role NOT IN ('LOCKED', 'ADMIN')", nativeQuery = true)
    int lockIfLockable(@Param("id") String id, @Param("now") LocalDateTime now);

    /** D-AF-17 — mở khoá chỉ khi hàng còn LOCKED; trả role đã chọn, xoá {@code roleBeforeLock}. Đếm 0 ⇒ đã có lượt khác mở. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "UPDATE \"User\" SET role = CAST(:role AS public.\"UserRole\"), \"roleBeforeLock\" = NULL, \"updatedAt\" = :now "
            + "WHERE id = :id AND role = 'LOCKED'", nativeQuery = true)
    int unlockIfLocked(@Param("id") String id, @Param("role") String role, @Param("now") LocalDateTime now);
}
