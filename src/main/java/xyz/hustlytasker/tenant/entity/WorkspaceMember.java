package xyz.hustlytasker.tenant.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

@Entity
@Table(name = "\"WorkspaceMember\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WorkspaceMember implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, columnDefinition = "text")
    private WorkspaceRole role = WorkspaceRole.MEMBER;

    @Builder.Default
    @Column(name = "\"joinedAt\"", nullable = false, updatable = false)
    private LocalDateTime joinedAt = LocalDateTime.now();

    /** In this folder because a task was assigned to them (V109), not because anyone invited them to it. A folder invite clears it. */
    @Builder.Default
    @Column(name = "\"assignedOnly\"", nullable = false)
    private boolean assignedOnly = false;

    /** An Editor who joined through an assignment sees only their own tasks here: no marketplace, no unassigned task. */
    public boolean seesOnlyAssignedTasks() {
        return assignedOnly && role == WorkspaceRole.MEMBER;
    }
}
