package xyz.hustlytasker.user.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.user.entity.UserDashboardLayout;

import java.time.LocalDateTime;

/**
 * {@link UserDashboardLayout} không implements {@code WorkspaceScopedEntity} (bố cục thuộc một NGƯỜI), nên
 * {@code WorkspaceScopedRepositoryTest} bỏ qua repository này. Mọi lượt đọc/ghi đều theo khoá chính {@code userId}.
 */
@Repository
public interface UserDashboardLayoutRepository extends JpaRepository<UserDashboardLayout, String> {

    /**
     * Ghi đè bố cục, tạo dòng nếu chưa có — MỘT câu {@code ON CONFLICT}, không tra-rồi-ghi: lượt lưu đầu tiên từ hai tab
     * cùng lúc sẽ va khoá chính nếu đi đường {@code findById} + {@code save}, và trong Postgres câu lỗi làm hỏng cả
     * transaction nên không bắt-rồi-thử-lại tại chỗ được. Hai lượt đua nhau thì lượt đến sau thắng — đúng ngữ nghĩa
     * "ghi đè toàn bộ" của request.
     *
     * @param widgetsJson     mảng JSON id widget, đã chuẩn hoá ở service
     * @param sizePresetsJson object JSON id → cỡ, đã bỏ {@code "comfortable"}
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            INSERT INTO "UserDashboardLayout" ("userId", widgets, "sizePresets", "createdAt", "updatedAt")
            VALUES (:userId, CAST(:widgets AS jsonb), CAST(:sizePresets AS jsonb), :now, :now)
            ON CONFLICT ("userId") DO UPDATE
               SET widgets = EXCLUDED.widgets,
                   "sizePresets" = EXCLUDED."sizePresets",
                   "updatedAt" = EXCLUDED."updatedAt"
            """, nativeQuery = true)
    int upsert(@Param("userId") String userId,
               @Param("widgets") String widgetsJson,
               @Param("sizePresets") String sizePresetsJson,
               @Param("now") LocalDateTime now);
}
