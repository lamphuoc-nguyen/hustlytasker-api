package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.client.entity.BrandKind;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.crm.entity.ClientInvite;
import xyz.hustlytasker.crm.entity.ClientInviteSession;
import xyz.hustlytasker.crm.repository.ClientContactRepository;
import xyz.hustlytasker.crm.repository.ClientInviteRepository;
import xyz.hustlytasker.crm.repository.ClientInviteSessionRepository;
import xyz.hustlytasker.review.contact.ContactShareAccess;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * W5 review fix — taking back what a contact's personal links opened, in one place: the review guest sessions AND the
 * {@code ShareLinkUnlock} rows a password-protected client link got (V74 {@code ClientInviteSession.shareLinkUnlockId}).
 * Used when an invite is revoked, a contact archived, a contact narrowed to another project, or a client moved to another
 * brand — the last two being the cases where {@code open()} and the recipient directory already treat the contact as no
 * longer belonging on the task ({@link TaskBrandScope}).
 *
 * <p>Invites are not revoked by the scope cases: the agency may widen the contact again, and the link then works again.
 * What it cannot take back is the {@code /r/} slug a client already landed on — see {@link ContactShareAccess#endAccess}.
 */
@Component
@RequiredArgsConstructor
class ClientInviteAccess {

    private final ClientInviteRepository inviteRepository;
    private final ClientInviteSessionRepository inviteSessionRepository;
    private final ClientContactRepository contactRepository;
    private final TaskRepository taskRepository;
    private final TaskBrandScope taskBrandScope;
    private final ContactShareAccess contactShareAccess;

    /** Ends every session and unlock these invites' personal links opened. Returns how many sessions that was. */
    int endAccess(Collection<String> inviteIds) {
        List<String> ids = inviteIds == null ? List.of() : inviteIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return 0;
        }
        List<ClientInviteSession> opened = inviteSessionRepository.findByInviteIdIn(ids);
        if (opened.isEmpty()) {
            return 0;
        }
        contactShareAccess.endAccess(opened.stream().map(ClientInviteSession::getGuestSessionId).toList(),
                opened.stream().map(ClientInviteSession::getShareLinkUnlockId).filter(Objects::nonNull).toList());
        return opened.size();
    }

    /**
     * Of these live invites, ends the access of those whose task no longer admits their contact (another project, another
     * brand, an internal brand). {@code contact} non-null: every invite is that contact's, as it is NOW (unsaved changes
     * included). Returns the invites whose access was ended.
     */
    List<String> endWhereNoLongerEligible(String profileId, Collection<ClientInvite> invites, ClientContact contact) {
        List<String> ended = new ArrayList<>();
        for (ClientInvite invite : invites) {
            ClientContact who = contact != null ? contact
                    : contactRepository.findById(invite.getContactId()).orElse(null);
            Task task = taskRepository.findById(invite.getTaskId()).orElse(null);
            boolean eligible = who != null && task != null && taskBrandScope.of(task, profileId)
                    .filter(scope -> scope.brand().getBrandKind() != BrandKind.INTERNAL)
                    .map(scope -> scope.admitsExisting(who, invite))
                    .orElse(false);
            if (!eligible) {
                ended.add(invite.getId());
            }
        }
        endAccess(ended);
        return ended;
    }

    /**
     * A client (brand or project) just moved under another brand, or became a brand itself: on its tasks, the contacts of
     * the brand they no longer belong to lose what their links opened. Returns the invites whose access was ended.
     */
    List<String> endWhereNoLongerEligibleOnTasksOf(String profileId, Integer clientId) {
        return endWhereNoLongerEligible(profileId, inviteRepository.findLiveOnTasksOfClient(clientId, profileId), null);
    }
}
