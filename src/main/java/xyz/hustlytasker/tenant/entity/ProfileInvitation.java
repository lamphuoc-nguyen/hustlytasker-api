package xyz.hustlytasker.tenant.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;

/**
 * An invitation into an agency, with no folder (V109). Accepting gives the person {@link ProfileRole#USER} and nothing else: a
 * folder comes with the first task assigned to them there ({@code FolderAssigneeService}). History is kept, like
 * {@link WorkspaceInvitation}; the only uniqueness is one PENDING row per (profile, person).
 */
@Entity
@Table(name = "\"ProfileInvitation\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProfileInvitation extends BaseEntity implements ProfileScopedEntity {

    /** The one rule for who may invite, revoke and read the list; {@code ProfileResponse.canInviteToAgency} reports it. */
    public static final ProfileRole MIN_INVITER_ROLE = ProfileRole.ADMIN;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"invitedUserId\"", nullable = false, columnDefinition = "text")
    private String invitedUserId;

    @Column(name = "\"invitedById\"", nullable = false, columnDefinition = "text")
    private String invitedById;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private InvitationStatus status = InvitationStatus.PENDING;

    @Column(name = "message", columnDefinition = "text")
    private String message;

    @Column(name = "\"expiresAt\"", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"respondedAt\"")
    private LocalDateTime respondedAt;
}
