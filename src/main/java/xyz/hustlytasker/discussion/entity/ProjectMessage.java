package xyz.hustlytasker.discussion.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;
import java.util.List;

/**
 * One message in a discussion channel (V40, V42): a project's team channel or a brand's client conversation
 * ({@code clientId} + {@code audience}), or a direct message between two teammates ({@code dmKey}).
 */
@Entity
@Table(name = "\"ProjectMessage\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectMessage implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    /** The project (a client or campaign) — null for a direct message. */
    @Column(name = "\"clientId\"", updatable = false)
    private Integer clientId;

    /** A direct message's pair — the two user ids sorted, joined with ':'. Null in a project/client channel. */
    @Column(name = "\"dmKey\"", updatable = false, columnDefinition = "text")
    private String dmKey;

    /** TEAM, or CLIENT for a brand's conversation the client also sees (V42). */
    @Builder.Default
    @Column(name = "audience", nullable = false, updatable = false, columnDefinition = "text")
    private String audience = "TEAM";

    /** TEAM (authorId) or CLIENT (through a portal link: viaShareLinkId + authorLabel). */
    @Builder.Default
    @Column(name = "\"authorKind\"", nullable = false, updatable = false, columnDefinition = "text")
    private String authorKind = "TEAM";

    @Column(name = "\"viaShareLinkId\"", updatable = false, columnDefinition = "text")
    private String viaShareLinkId;

    @Column(name = "\"authorLabel\"", updatable = false, columnDefinition = "text")
    private String authorLabel;

    @Column(name = "\"authorId\"", columnDefinition = "text")
    private String authorId;

    @Column(name = "body", nullable = false, columnDefinition = "text")
    private String body;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "mentions", columnDefinition = "jsonb")
    private List<String> mentions;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"taskRefs\"", columnDefinition = "jsonb")
    private List<String> taskRefs;

    /** Brands/projects referenced with '#' (V42). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"clientRefs\"", columnDefinition = "jsonb")
    private List<Integer> clientRefs;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "\"deletedAt\"")
    private LocalDateTime deletedAt;

    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
