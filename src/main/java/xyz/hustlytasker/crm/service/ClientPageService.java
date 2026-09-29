package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.request.ClientPageRequest;
import xyz.hustlytasker.crm.dto.response.ClientPageResponse;

import java.util.List;

/**
 * V59 — a project's extra cards ("+ New page"): documents and link lists beside the brief. Same gates as the
 * project's links: workspace ADMIN+ to read; profile ADMIN+ and a writable plan to change.
 */
public interface ClientPageService {

    List<ClientPageResponse> getPages(String callerUserId, String workspaceId, Integer clientId);

    ClientPageResponse createPage(String callerUserId, String workspaceId, Integer clientId, ClientPageRequest request);

    ClientPageResponse updatePage(String callerUserId, String workspaceId, Integer clientId, String pageId,
                                  ClientPageRequest request);

    void deletePage(String callerUserId, String workspaceId, Integer clientId, String pageId);
}
