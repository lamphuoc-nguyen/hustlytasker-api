package xyz.hustlytasker.availability.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;
import java.time.LocalDateTime;

@Entity
@Table(name = "\"ScheduleException\"")
public class ScheduleException implements WorkspaceScopedEntity {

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

    @Column(name = "\"startTime\"", nullable = false)
    private String startTime;

    @Column(name = "\"endTime\"", nullable = false)
    private String endTime;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(nullable = false)
    private ScheduleExceptionType type;

    @Column
    private String reason;

    // Cột có thật trong `V1__baseline.sql:1371` (NOT NULL DEFAULT 'Asia/Ho_Chi_Minh'), lượt P1 đầu
    // tiên bỏ sót. Ánh xạ nó ở đây vì D4 (mọi so sánh quá khứ/tương lai phải theo timezone của user)
    // không có chỗ để đứng nếu cột này vô hình với tầng Java. Giá trị mặc định lặp lại default của DB
    // để hàng do JPA chèn giống hệt hàng do SQL chèn.
    @Column(nullable = false)
    private String timezone = "Asia/Ho_Chi_Minh";

    // Baseline cho phép NULL (`"updatedById" text`), không như migration trùng lặp đã tuyên bố.
    @Column(name = "\"updatedById\"")
    private String updatedById;

    // Cùng lý do như `ScheduleRule.version`: cột có sẵn trong baseline, và hai bảng chị em phải có
    // cùng ngữ nghĩa khoá lạc quan — một bảng có, một bảng không là cái bẫy im lặng.
    @Version
    @Column(nullable = false)
    private Integer version = 0;

    // P1 MỤC 4 — field initializer này CHỈ là lưới đỡ (đồng hồ hệ thống trần), không phải nguồn sự
    // thật: Hibernate luôn đưa cột này vào câu INSERT với giá trị hiện có trong field, kể cả khi field
    // là null — tức bỏ initializer sẽ ném NULL tường minh và ĐÈ mất `DEFAULT CURRENT_TIMESTAMP` của
    // baseline, vỡ NOT NULL cho bất kỳ chỗ nào seed thẳng qua repository mà quên set (có test
    // Testcontainers làm vậy — `AvailabilityGatesTaskCreationIntegrationTest.seedException` không set
    // cả `createdAt` lẫn `updatedAt`). Đường ghi thật (`AvailabilityServiceImpl`) set tường minh bằng
    // `LocalDateTime.now(clock)` lúc tạo mới, đè initializer này — cùng khuôn `updatedAt` đã dùng.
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
    public String getStartTime() { return startTime; }
    public void setStartTime(String startTime) { this.startTime = startTime; }
    public String getEndTime() { return endTime; }
    public void setEndTime(String endTime) { this.endTime = endTime; }
    public ScheduleExceptionType getType() { return type; }
    public void setType(ScheduleExceptionType type) { this.type = type; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public String getUpdatedById() { return updatedById; }
    public void setUpdatedById(String updatedById) { this.updatedById = updatedById; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
