package xyz.hustlytasker.crm.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.crm.entity.Project;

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

    // Round A2 (owner Q3, 2026-10-12): `findByIdIn` + `IdNameProjection` (project names of the analytics "Hồ sơ vi phạm"
    // screen, P4 E1) are gone with error logs.
}
