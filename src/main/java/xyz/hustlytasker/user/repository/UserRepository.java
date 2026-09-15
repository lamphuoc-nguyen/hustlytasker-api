package xyz.hustlytasker.user.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, String> {

    Optional<User> findByUsername(String username);

    Optional<User> findByEmail(String email);

    Optional<User> findByGoogleId(String googleId);

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);

    @Query("SELECT u FROM User u WHERE u.email = :identifier OR u.username = :identifier")
    Optional<User> findByEmailOrUsername(@Param("identifier") String identifier);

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
