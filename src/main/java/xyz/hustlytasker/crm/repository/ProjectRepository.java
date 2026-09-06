package xyz.hustlytasker.crm.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.crm.entity.Project;

import java.util.List;

/**
 * F15 Giai đoạn B — {@code createProject} (D3: zero sequence coverage) chưa được build, nên repository
 * này cố ý chưa có method tuỳ biến nào ngoài {@link JpaRepository}'s sẵn có — thêm method trước khi có một
 * hành động thật cần nó là đoán hình dạng truy vấn từ tên method, đúng thứ D3 khuyến nghị tránh. Giai đoạn
 * C thêm method khi build hành động cụ thể (vd liệt kê Project theo {@code clientId} cho
 * {@code getClientDetail}).
 *
 * <p>Giai đoạn C cũng gắn tạm {@link #acquireAdvisoryLock} lên đây — {@code crm} chưa có bảng nào khác của
 * riêng mình để "mượn chỗ" như {@code PayrollLockRepository}/{@code InvoiceRepository} đã làm cho module
 * của họ, và {@code pg_advisory_xact_lock} không thật sự thao tác trên bảng {@code Project}.
 */
@Repository
public interface ProjectRepository extends JpaRepository<Project, Integer> {

    /**
     * {@code pg_advisory_xact_lock}: tự giải phóng khi transaction hiện tại commit/rollback. Tiền tố key
     * {@code "crm:client-name:"} (D5) — {@code hashtext} là MỘT namespace 32-bit dùng chung cho MỌI advisory
     * lock của cả dự án, thiếu tiền tố là một collision âm thầm với khoá không liên quan (cùng cảnh báo
     * {@code PayrollLockRepository}/{@code InvoiceRepository} đã ghi). Key thật: {@code "crm:client-name:" +
     * profileId + ":" + normalizedName + ":" + parentId} (service ghép, msg#14-15).
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireAdvisoryLock(@Param("key") String key);

    // F15 Giai đoạn G — getClientDetail (D11): danh sách Project của một Client, nested vào phần detail.
    @CrossWorkspaceQuery("Client là Profile-scoped, không phải Workspace-scoped (schema facts F15 §0) — " +
            "một client có thể có Project ở nhiều workspace khác nhau CỦA CÙNG profile đó. clientId đã " +
            "được resolve qua clientRepository.findByIdAndProfileId (profile là ranh giới đúng) trước khi " +
            "gọi tới đây, cùng lý do WorkspaceMemberRepository's profileId-scoped queries.")
    java.util.List<Project> findByClientId(Integer clientId);

    /**
     * P4 {@code E1} ({@code analytics}) — tên dự án cho một nhúm id, hiển thị trên màn "Hồ sơ vi
     * phạm". Projection chứ không {@link Project}: caller ở module khác chỉ cần đúng hai cột, và
     * {@code crm::repository} mở ra là để phục vụ đúng lượt đọc này chứ không phải để giao entity.
     */
    @CrossWorkspaceQuery("Tập id đến từ Task.projectId của những task ĐÃ lọc theo workspaceId của "
            + "người gọi, nên trục tenant đã được kẹp một tầng trên. Không tự lọc Project.workspaceId "
            + "ở đây là CÓ CHỦ ĐÍCH: cột đó nullable với ON DELETE SET NULL (xem javadoc Project), nên "
            + "một dự án từng thuộc workspace đã bị xoá sẽ có workspaceId null và biến mất khỏi màn "
            + "hình — hệ cũ vẫn hiện tên nó, và mất một cái tên trên UI không đổi lại được gì về an "
            + "toàn khi id vốn đã do phía server chọn ra.")
    List<IdNameProjection> findByIdIn(java.util.Collection<Integer> ids);

    interface IdNameProjection {
        Integer getId();

        String getName();
    }
}
