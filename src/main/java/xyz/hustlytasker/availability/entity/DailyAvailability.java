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

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"schedule24slot\"", nullable = false)
    private Map<String, String> schedule24slot;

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
