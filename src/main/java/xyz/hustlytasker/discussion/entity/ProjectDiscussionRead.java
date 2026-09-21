package xyz.hustlytasker.discussion.entity;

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

/** How far one person has read one discussion channel (V40, V42) — one row per (channel, person). */
@Entity
@Table(name = "\"ProjectDiscussionRead\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectDiscussionRead implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"clientId\"", updatable = false)
    private Integer clientId;

    @Column(name = "\"dmKey\"", updatable = false, columnDefinition = "text")
    private String dmKey;

    @Builder.Default
    @Column(name = "audience", nullable = false, updatable = false, columnDefinition = "text")
    private String audience = "TEAM";

    @Column(name = "\"userId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"lastReadAt\"", nullable = false)
    private LocalDateTime lastReadAt;
}
