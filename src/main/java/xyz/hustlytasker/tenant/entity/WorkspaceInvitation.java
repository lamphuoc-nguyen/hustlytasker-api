package xyz.hustlytasker.tenant.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

@Entity
@Table(name = "\"WorkspaceInvitation\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WorkspaceInvitation extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    // Out of scope for F03 (B1a decision) — always null; reserved for the not-yet-registered-user
    // invite flow, backlogged to F05.
    @Column(name = "\"invitedUserId\"", columnDefinition = "text")
    private String invitedUserId;

    // Out of scope for F03 (B1a decision) — always null.
    @Column(name = "\"invitedEmail\"", columnDefinition = "text")
    private String invitedEmail;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, columnDefinition = "text")
    private WorkspaceRole role = WorkspaceRole.MEMBER;

    @Column(name = "token", nullable = false, columnDefinition = "text")
    private String token;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private InvitationStatus status = InvitationStatus.PENDING;

    @Column(name = "\"invitedById\"", nullable = false, columnDefinition = "text")
    private String invitedById;

    @Column(name = "message", columnDefinition = "text")
    private String message;

    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"respondedAt\"")
    private LocalDateTime respondedAt;

    // Out of scope for F03 (B1a decision) — always null.
    @Column(name = "\"clientId\"")
    private Integer clientId;

    // Out of scope for F03 (B1a decision) — always false.
    @Builder.Default
    @Column(name = "\"isClientInvite\"", nullable = false)
    private boolean isClientInvite = false;
}
