package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.request.ClientLinkRequest;
import xyz.hustlytasker.crm.dto.response.ClientLinkResponse;

import java.util.List;

/**
 * The "Links & external resources" card of a project (a {@code Client} for now). Video review R3 (owner answer Q1 = C):
 * the links belong to the WORKSPACE — each workspace has its own list. Reading: a member who can see the project (or holds
 * EDIT_LINKS on it). Writing (D1): the workspace Owner, or EDIT_LINKS covering the project in this workspace; plan write lock.
 */
public interface ClientLinkService {

    List<ClientLinkResponse> getLinks(String callerUserId, String workspaceId, Integer clientId);

    /** Rejects a URL that isn't http(s) with a host ({@code CRM_CLIENT_LINK_INVALID_URL}) and a 51st link. */
    ClientLinkResponse createLink(String callerUserId, String workspaceId, Integer clientId, ClientLinkRequest request);

    ClientLinkResponse updateLink(String callerUserId, String workspaceId, Integer clientId, String linkId,
                                  ClientLinkRequest request);

    void deleteLink(String callerUserId, String workspaceId, Integer clientId, String linkId);
}
