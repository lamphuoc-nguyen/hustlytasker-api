package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.ReviewActivity;

import java.util.Collection;
import java.util.List;

/** F07 Giai đoạn B chỉ {@code save()}; F08 C3 thêm một câu đọc — xem javadoc {@link ReviewActivity}. */
@Repository
public interface ReviewActivityRepository extends JpaRepository<ReviewActivity, String> {

    /**
     * Nhật ký hoạt động của một version, cũ nhất trước. §4 luật 4 của F08 ("mỗi cú lật ghi một
     * dòng") chỉ có nghĩa nếu ĐẾM được — đây là câu đọc để làm việc đó.
     *
     * <p>Lọc theo {@code versionId} chứ không phải {@code findAll()}: bài học F08-13 (một test cũ
     * assert cả bảng chỉ có đúng một dòng, và đỏ ngay khi có test thứ hai dùng chung Testcontainers,
     * dù code production hoàn toàn đúng).
     *
     * <p><b>{@code workspaceId} đứng đầu chữ ký dù {@code versionId} đã đủ hẹp về mặt dữ liệu.</b>
     * {@code WorkspaceScopedRepositoryTest} bắt đúng chỗ này khi bản đầu chỉ lọc theo
     * {@code versionId} — và nó có lý: "versionId này thuộc workspace nào" là một sự thật ở BẢNG
     * KHÁC, nên một câu chỉ lọc versionId sẽ rò dữ liệu ngay khi có ai đó truyền vào một id lấy từ
     * nơi chưa kiểm quyền. Điều kiện nằm trong WHERE thì không quên được.
     */
    List<ReviewActivity> findByWorkspaceIdAndVersionIdOrderByCreatedAtAsc(String workspaceId, String versionId);

    /** VX-E11 — one kind of activity for many assets at once (a task list's outputs), oldest first. */
    List<ReviewActivity> findByWorkspaceIdAndAssetIdInAndTypeOrderByCreatedAtAsc(
            String workspaceId, java.util.Collection<String> assetIds, String type);

    /**
     * RV C7 — lịch sử trạng thái của một asset: các loại activity cho trước, cũ nhất trước. {@code workspaceId}
     * trong WHERE cùng lý do câu trên.
     */
    List<ReviewActivity> findByWorkspaceIdAndAssetIdAndTypeInOrderByCreatedAtAsc(
            String workspaceId, String assetId, Collection<String> types);
}
