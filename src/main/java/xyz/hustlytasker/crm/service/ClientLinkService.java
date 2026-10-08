package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.request.ClientLinkRequest;
import xyz.hustlytasker.crm.dto.response.ClientLinkResponse;

import java.util.List;

/**
 * The "Links & external resources" card of a project (a {@code Client} for now). Same access split as
 * {@link ClientService}: reading needs workspace ADMIN (same as {@code getClients}); writing needs profile
 * ADMIN and passes the plan write lock, because the client tree belongs to the whole profile.
 */
public interface ClientLinkService {

    List<ClientLinkResponse> getLinks(String callerUserId, String workspaceId, Integer clientId);

    /** Rejects a URL that isn't http(s) with a host ({@code CRM_CLIENT_LINK_INVALID_URL}) and a 51st link. */
    ClientLinkResponse createLink(String callerUserId, String workspaceId, Integer clientId, ClientLinkRequest request);

    ClientLinkResponse updateLink(String callerUserId, String workspaceId, Integer clientId, String linkId,
                                  ClientLinkRequest request);

    void deleteLink(String callerUserId, String workspaceId, Integer clientId, String linkId);
}
