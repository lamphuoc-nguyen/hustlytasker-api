package xyz.hustlytasker.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;

/** V49 (VX-E18) — one agency's default for one event on one channel. No row = on. */
@Entity
@Table(name = "\"AgencyNotificationDefault\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AgencyNotificationDefault implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "event", nullable = false, updatable = false, columnDefinition = "text")
    private String event;

    @Column(name = "channel", nullable = false, updatable = false, columnDefinition = "text")
    private String channel;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "\"updatedById\"", columnDefinition = "text")
    private String updatedById;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;
}
