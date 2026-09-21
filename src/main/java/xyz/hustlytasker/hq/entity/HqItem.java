package xyz.hustlytasker.hq.entity;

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
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** A card on an HQ board (V35): a title, optional notes, an optional assignee, and the stage it sits on. */
@Entity
@Table(name = "\"HqItem\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class HqItem implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"boardId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String boardId;

    @Column(name = "\"stageId\"", nullable = false, columnDefinition = "text")
    private String stageId;

    @Column(name = "title", nullable = false, columnDefinition = "text")
    private String title;

    @Column(name = "notes", columnDefinition = "text")
    private String notes;

    @Column(name = "\"assigneeId\"", columnDefinition = "text")
    private String assigneeId;

    @Builder.Default
    @Column(name = "\"sortOrder\"", nullable = false)
    private Integer sortOrder = 0;

    @Column(name = "\"createdById\"", columnDefinition = "text")
    private String createdById;

    // ─── VX-D23 (V36): the item page

    /** The item's document (rich text, sanitized when shown). */
    @Column(name = "document", columnDefinition = "text")
    private String document;

    /** Compare-and-set counter for the autosaving editor — see {@code HqItemRepository.casSaveDocument}. */
    @Builder.Default
    @Column(name = "\"documentVersion\"", nullable = false)
    private Integer documentVersion = 0;

    @Column(name = "\"documentUpdatedAt\"")
    private LocalDateTime documentUpdatedAt;

    @Column(name = "\"documentUpdatedById\"", columnDefinition = "text")
    private String documentUpdatedById;

    /** Last "Notify team". A document saved after this has unannounced changes. */
    @Column(name = "\"announcedAt\"")
    private LocalDateTime announcedAt;

    @Column(name = "\"announcedById\"", columnDefinition = "text")
    private String announcedById;

    @Column(name = "\"dueDate\"")
    private LocalDate dueDate;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "fields", columnDefinition = "jsonb")
    private List<HqField> fields;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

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
