package xyz.hustlytasker.availability.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;
import java.time.LocalDateTime;

@Entity
@Table(name = "\"ScheduleRule\"")
public class ScheduleRule implements WorkspaceScopedEntity {

    @Id
    private String id;

    @Column(name = "\"userId\"", nullable = false)
    private String userId;

    @Column(name = "\"workspaceId\"", nullable = false)
    private String workspaceId;

    @Column(name = "\"profileId\"", nullable = false)
    private String profileId;

    @Column(name = "\"dayOfWeek\"", nullable = false)
    private Integer dayOfWeek;

    @Column(name = "\"startTime\"", nullable = false)
    private String startTime;

    @Column(name = "\"endTime\"", nullable = false)
    private String endTime;

    @Column(nullable = false)
    private String timezone;

    @Column(name = "\"isActive\"", nullable = false)
    private Boolean isActive = true;

    // Baseline cho phép NULL (`V1__baseline.sql:1393` — `"updatedById" text`), không như migration
    // trùng lặp đã tuyên bố.
    @Column(name = "\"updatedById\"")
    private String updatedById;

    @Version
    @Column(nullable = false)
    private Integer version = 0;

    // P1 MỤC 4 — field initializer này CHỈ là lưới đỡ (đồng hồ hệ thống trần), không phải nguồn sự
    // thật: Hibernate luôn đưa cột này vào câu INSERT với giá trị hiện có trong field, kể cả khi field
    // là null — tức bỏ initializer sẽ ném NULL tường minh và ĐÈ mất `DEFAULT CURRENT_TIMESTAMP` của
    // baseline, vỡ NOT NULL cho bất kỳ chỗ nào seed thẳng qua repository mà quên set (có test
    // Testcontainers làm vậy — `AvailabilityIdorIntegrationTest.seedRule`). Đường ghi thật
    // (`AvailabilityServiceImpl`) set tường minh bằng `LocalDateTime.now(clock)` lúc tạo mới, đè
    // initializer này — cùng khuôn `updatedAt` đã dùng từ trước.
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
    public Integer getDayOfWeek() { return dayOfWeek; }
    public void setDayOfWeek(Integer dayOfWeek) { this.dayOfWeek = dayOfWeek; }
    public String getStartTime() { return startTime; }
    public void setStartTime(String startTime) { this.startTime = startTime; }
    public String getEndTime() { return endTime; }
    public void setEndTime(String endTime) { this.endTime = endTime; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public Boolean getIsActive() { return isActive; }
    public void setIsActive(Boolean active) { isActive = active; }
    public String getUpdatedById() { return updatedById; }
    public void setUpdatedById(String updatedById) { this.updatedById = updatedById; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
