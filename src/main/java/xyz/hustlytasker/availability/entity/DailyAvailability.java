package xyz.hustlytasker.availability.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;
import java.time.LocalDateTime;
import java.util.Map;

@Entity
@Table(name = "\"DailyAvailability\"")
public class DailyAvailability implements WorkspaceScopedEntity {

    @Id
    private String id;

    @Column(name = "\"userId\"", nullable = false)
    private String userId;

    @Column(name = "\"workspaceId\"", nullable = false)
    private String workspaceId;

    @Column(name = "\"profileId\"", nullable = false)
    private String profileId;

    @Column(nullable = false)
    private LocalDateTime date;

    // ⚠️ Tên cột là `schedule`, KHÔNG phải `schedule24slot`. Bảng này có DDL từ `V1__baseline.sql:674`
    // và cột ở đó tên là `schedule` (jsonb, không trích dẫn ⇒ chữ thường). `schedule24slot` là tên
    // của KHÁI NIỆM trong diagram P1 và là khoá JSON của API — nên field/getter/DTO giữ tên đó, chỉ
    // riêng ánh xạ cột phải theo sự thật dưới đĩa. Lượt P1 đầu tiên đã đặt `name = "schedule24slot"`
    // và tự tạo cột đó trong một migration trùng lặp; xem package-info.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "schedule", nullable = false)
    private Map<String, String> schedule24slot;

    // P1 MỤC 4 — field initializer này CHỈ là lưới đỡ (đồng hồ hệ thống trần), không phải nguồn sự
    // thật: Hibernate luôn đưa cột này vào câu INSERT với giá trị hiện có trong field, kể cả khi field
    // là null — tức bỏ initializer sẽ ném NULL tường minh và ĐÈ mất `DEFAULT CURRENT_TIMESTAMP` của
    // `V1__baseline.sql:681`, vỡ NOT NULL cho bất kỳ chỗ nào seed thẳng qua repository mà quên set
    // (có ít nhất một test Testcontainers làm vậy). Đường ghi thật (`AvailabilityServiceImpl`) set
    // tường minh bằng `LocalDateTime.now(clock)` lúc tạo mới, đè initializer này — cùng khuôn
    // `updatedAt` đã dùng từ trước.
    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    // Getters and Setters
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    @Override
    public String getWorkspaceId() { return workspaceId; }
    public void setWorkspaceId(String workspaceId) { this.workspaceId = workspaceId; }
    public String getProfileId() { return profileId; }
    public void setProfileId(String profileId) { this.profileId = profileId; }
    public LocalDateTime getDate() { return date; }
    public void setDate(LocalDateTime date) { this.date = date; }
    public Map<String, String> getSchedule24slot() { return schedule24slot; }
    public void setSchedule24slot(Map<String, String> schedule24slot) { this.schedule24slot = schedule24slot; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
