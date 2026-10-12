package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.request.ClientContactRequest;
import xyz.hustlytasker.crm.dto.response.ClientContactResponse;
import xyz.hustlytasker.crm.dto.response.ClientContactUnsubscribeResponse;

import java.util.List;

/**
 * W5-C — the client contact directory of a brand (and its projects). Contact details are PII: every call needs workspace
 * OWNER/ADMIN (an editor or a CLIENT user gets 403 · 1103, another profile's brand 404 · 1215); writes also need profile
 * ADMIN and pass the plan write lock, like every other edit of the client tree ({@code ClientLinkService}).
 *
 * <p>The path's {@code clientId} may name the brand or one of its projects: on a project, the list holds the contacts who
 * hear about that project (brand-wide + the project's own); a contact always belongs to the brand.
 */
public interface ClientContactService {

    List<ClientContactResponse> listContacts(String callerUserId, String workspaceId, Integer clientId,
                                             Integer projectId, boolean includeArchived);

    ClientContactResponse createContact(String callerUserId, String workspaceId, Integer clientId,
                                        ClientContactRequest request);

    ClientContactResponse updateContact(String callerUserId, String workspaceId, Integer clientId, String contactId,
                                        ClientContactRequest request);

    /** Archive (never a hard delete: invites and sessions point at it). Ends the sessions its personal links opened. */
    void archiveContact(String callerUserId, String workspaceId, Integer clientId, String contactId);

    /** Public: what the unsubscribe page shows (masked email). Unknown token -> 404 · 1592. */
    ClientContactUnsubscribeResponse previewUnsubscribe(String token);

    /** Public: the person opts out of client emails (other channels unchanged). Idempotent. */
    ClientContactUnsubscribeResponse unsubscribe(String token);
}
