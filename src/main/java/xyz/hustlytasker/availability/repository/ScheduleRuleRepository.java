package xyz.hustlytasker.availability.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.hustlytasker.availability.entity.ScheduleRule;
import java.util.List;

public interface ScheduleRuleRepository extends JpaRepository<ScheduleRule, String> {
    List<ScheduleRule> findByWorkspaceIdAndUserId(String workspaceId, String userId);
    List<ScheduleRule> findByWorkspaceIdAndUserIdIn(String workspaceId, List<String> userIds);
    List<ScheduleRule> findByWorkspaceId(String workspaceId);

    /**
     * Xoá có phạm vi — thay cho {@code deleteById(ruleId)} trần mà lượt P1 đầu tiên dùng.
     *
     * <p><b>Cả ba cột đều bắt buộc, và mỗi cột chặn một lối tấn công khác nhau:</b>
     * {@code workspaceId} chặn thành viên workspace này xoá dòng của workspace khác;
     * {@code userId} chặn thành viên xoá lịch của ĐỒNG NGHIỆP trong CÙNG workspace — vế thứ hai
     * này là vế mà một guard chỉ kiểm {@code verifyAccess(workspaceId, MEMBER)} không bao giờ thấy.
     *
     * <p><b>Vì sao là derived delete chứ không {@code @Modifying @Query}:</b> tránh hẳn cái bẫy
     * {@code N22} ({@code clearAutomatically} thiếu {@code flushAutomatically} ⇒ lệnh UPDATE của
     * entity biến mất im lặng — đã cắn thật ở P6 {@code C11}). Derived delete nạp entity rồi
     * {@code remove}, nên không có vấn đề cache/flush, và nó trả về SỐ DÒNG đã xoá — thứ mà tầng
     * service cần để phân biệt "xoá được" với "không phải của bạn / không tồn tại".
     *
     * <p>⚠️ {@code WorkspaceScopedRepositoryTest} <b>không</b> soi method này (nó cố ý bỏ qua
     * lookup/xoá một-dòng-theo-khoá-chính, xem javadoc của nó), và cũng chính vì thế nó đã không
     * soi {@code deleteById} — lưới tự động KHÔNG phải thứ đã bắt lỗi này, và
     * {@code PROJECT_STATE} từng ghi ngược lại. Lá chắn ở đây là test tay trong
     * {@code AvailabilityIdorIntegrationTest}.
     */
    long deleteByIdAndWorkspaceIdAndUserId(String id, String workspaceId, String userId);
}
