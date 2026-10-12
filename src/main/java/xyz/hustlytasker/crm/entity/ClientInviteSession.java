package xyz.hustlytasker.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * W5-C (V73) — the review guest session a personal link opened. The session carries the contact's name + email like any
 * guest's (so comments and decisions read the same); this row is how {@code ClientRecipientDirectory} finds the CONTACT
 * behind a session, and how revoking an invite / archiving a contact ends the sessions it opened.
 */
@Entity
@Table(name = "\"ClientInviteSession\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientInviteSession implements WorkspaceScopedEntity {

    @Id
    @Column(name = "\"guestSessionId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String guestSessionId;

    @Column(name = "\"inviteId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String inviteId;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /**
     * V74 (W5 review fix) — the review {@code ShareLinkUnlock} this open minted (a password-protected client link; the
     * contact never learns the password), so ending the invite's access ends that unlock too. Null without a password.
     */
    @Column(name = "\"shareLinkUnlockId\"", updatable = false, columnDefinition = "text")
    private String shareLinkUnlockId;
}
