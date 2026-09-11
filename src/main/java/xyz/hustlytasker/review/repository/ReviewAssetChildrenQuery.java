package xyz.hustlytasker.review.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.dto.request.ReviewChildrenSort;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.util.ReviewChildrenCursor;

import java.util.List;

/**
 * RV G4 — trang asset của một thư mục, sắp theo khoá động và phân trang keyset.
 *
 * <p><b>Vì sao không phải method của {@code ReviewAssetRepository}:</b> 7 khoá × 2 chiều × (trang đầu | trang sau) là 28 câu
 * {@code @Query} gần như giống hệt. Ghép chuỗi JPQL ở đây là an toàn vì mọi mảnh ghép lấy từ {@link ReviewChildrenSort} (hằng
 * trong code) và chiều sắp là một boolean — không mảnh nào đến từ request; mọi giá trị người gọi đưa lên đều đi qua tham số.
 *
 * <p>Không phải {@code @Repository} Spring Data nên {@code WorkspaceScopedRepositoryTest} không quét tới — điều kiện
 * {@code a.workspaceId} vẫn nằm trong câu, không dựa vào việc caller đã kiểm thư mục.
 */
@Component
@RequiredArgsConstructor
public class ReviewAssetChildrenQuery {

    private final EntityManager entityManager;

    /** {@code head} null khi asset chưa có version hiện hành; {@code sortValue} là giá trị khoá DB đã tính, dùng cho con trỏ. */
    public record Row(ReviewAsset asset, ReviewVersion head, Object sortValue) {
    }

    public List<Row> page(String workspaceId, String folderId, ReviewChildrenSort sort, boolean ascending,
                          ReviewChildrenCursor.Position after, int fetchSize) {
        String key = sort.expression();
        StringBuilder jpql = new StringBuilder("SELECT a, v, ").append(key).append("""
                 FROM ReviewAsset a LEFT JOIN ReviewVersion v ON v.id = a.currentVersionId
                 WHERE a.workspaceId = :workspaceId AND a.folderId = :folderId AND a.deletedAt IS NULL
                """);
        if (after != null) {
            // Phá hoà luôn theo id TĂNG dần (như hệ cũ) — keyset vẫn đúng vì hai vế dùng cùng thứ tự với ORDER BY.
            jpql.append(" AND (").append(key).append(ascending ? " > " : " < ").append(":cursorValue")
                    .append(" OR (").append(key).append(" = :cursorValue AND a.id > :cursorId))");
        }
        jpql.append(" ORDER BY ").append(key).append(ascending ? " ASC" : " DESC").append(", a.id ASC");

        TypedQuery<Object[]> query = entityManager.createQuery(jpql.toString(), Object[].class)
                .setParameter("workspaceId", workspaceId)
                .setParameter("folderId", folderId)
                .setMaxResults(fetchSize);
        if (after != null) {
            query.setParameter("cursorValue", after.value()).setParameter("cursorId", after.id());
        }
        return query.getResultList().stream()
                .map(r -> new Row((ReviewAsset) r[0], (ReviewVersion) r[1], r[2]))
                .toList();
    }
}
