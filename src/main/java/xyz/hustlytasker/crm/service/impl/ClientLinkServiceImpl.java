package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.ClientLinkRequest;
import xyz.hustlytasker.crm.dto.response.ClientLinkResponse;
import xyz.hustlytasker.crm.entity.ProjectWorkspaceLink;
import xyz.hustlytasker.crm.repository.ProjectWorkspaceLinkRepository;
import xyz.hustlytasker.crm.service.ClientLinkService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;

/**
 * A project's "Links" card. Video review R3: the links belong to ONE workspace (owner answer Q1 = C; the shared
 * {@code ClientLink} rows are kept untouched as the V91 conversion's source and are never read here), and writing them is
 * the D1 edit {@code EDIT_LINKS} ({@link ProjectEditGuard}: Owner always, anyone else with a grant covering the project).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientLinkServiceImpl implements ClientLinkService {

    /** Enough for a campaign's Drive, moodboard and references; stops the card turning into a bookmark dump. */
    static final int MAX_LINKS_PER_CLIENT = 50;
    private static final String ACTIVE_STATUS = "ACTIVE";

    private final WorkspaceRepository workspaceRepository;
    private final ClientRepository clientRepository;
    private final ProjectWorkspaceLinkRepository linkRepository;
    private final AuditLogService auditLogService;
    private final EditorClientScope editorClientScope;
    private final ProjectEditGuard projectEditGuard;

    @Override
    @Transactional(readOnly = true)
    public List<ClientLinkResponse> getLinks(String callerUserId, String workspaceId, Integer clientId) {
        // Same order as ClientService#getClients: verifyAccess before any read of the Workspace row. A member reads the
        // links of a project in their scope; an EDIT_LINKS grant covering the project opens the read as well.
        WorkspaceRole role = editorClientScope.requireMember(callerUserId, workspaceId);
        String profileId = profileIdOf(workspaceId);
        if (!projectEditGuard.canEdit(callerUserId, workspaceId, ProjectEditGuard.EditKind.LINKS, clientId)) {
            editorClientScope.requireVisible(callerUserId, workspaceId, role, profileId, clientId);
        }
        loadClient(clientId, profileId);
        return linkRepository.findByWorkspaceIdAndClientIdOrderByCreatedAtAscIdAsc(workspaceId, clientId).stream()
                .map(ClientLinkResponse::fromEntity)
                .toList();
    }

    @Override
    @Transactional
    public ClientLinkResponse createLink(String callerUserId, String workspaceId, Integer clientId,
                                         ClientLinkRequest request) {
        String profileId = authorizeWrite(callerUserId, workspaceId, clientId);
        requireActive(loadClient(clientId, profileId));
        String url = validUrl(request.getUrl());
        if (linkRepository.countByWorkspaceIdAndClientId(workspaceId, clientId) >= MAX_LINKS_PER_CLIENT) {
            throw new AppException(ErrorCode.CRM_CLIENT_LINK_LIMIT);
        }

        ProjectWorkspaceLink saved = linkRepository.save(ProjectWorkspaceLink.builder()
                .clientId(clientId)
                .workspaceId(workspaceId)
                .profileId(profileId)
                .url(url)
                .label(request.getLabel().trim())
                .access(request.getAccess())
                .createdById(callerUserId)
                .build());
        audit(workspaceId, profileId, callerUserId, "crm.client_link_created", saved.getId());
        return ClientLinkResponse.fromEntity(saved);
    }

    @Override
    @Transactional
    public ClientLinkResponse updateLink(String callerUserId, String workspaceId, Integer clientId, String linkId,
                                         ClientLinkRequest request) {
        String profileId = authorizeWrite(callerUserId, workspaceId, clientId);
        requireActive(loadClient(clientId, profileId));
        ProjectWorkspaceLink link = linkRepository.findByIdAndWorkspaceIdAndClientId(linkId, workspaceId, clientId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_LINK_NOT_FOUND));

        link.setUrl(validUrl(request.getUrl()));
        link.setLabel(request.getLabel().trim());
        link.setAccess(request.getAccess());
        ProjectWorkspaceLink saved = linkRepository.saveAndFlush(link);
        audit(workspaceId, profileId, callerUserId, "crm.client_link_updated", linkId);
        return ClientLinkResponse.fromEntity(saved);
    }

    @Override
    @Transactional
    public void deleteLink(String callerUserId, String workspaceId, Integer clientId, String linkId) {
        String profileId = authorizeWrite(callerUserId, workspaceId, clientId);
        loadClient(clientId, profileId);
        ProjectWorkspaceLink link = linkRepository.findByIdAndWorkspaceIdAndClientId(linkId, workspaceId, clientId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_LINK_NOT_FOUND));
        linkRepository.delete(link);
        audit(workspaceId, profileId, callerUserId, "crm.client_link_deleted", linkId);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /** D1 (V02): membership + plan lock, then Owner or EDIT_LINKS covering this project in this workspace (1103). */
    private String authorizeWrite(String callerUserId, String workspaceId, Integer clientId) {
        return projectEditGuard.requireEdit(callerUserId, workspaceId, ProjectEditGuard.EditKind.LINKS,
                List.of(clientId)).profileId();
    }

    private String profileIdOf(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }

    private Client loadClient(Integer clientId, String profileId) {
        return clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
    }

    private static void requireActive(Client client) {
        if (!ACTIVE_STATUS.equals(client.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
    }

    /** http(s) with a host only — no javascript:, data:, file: or bare words the card would render as a link. */
    static String validUrl(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null && !uri.getHost().isBlank()) {
                return trimmed;
            }
        } catch (URISyntaxException e) {
            // Falls through to the same error as a wrong scheme.
        }
        throw new AppException(ErrorCode.CRM_CLIENT_LINK_INVALID_URL);
    }

    private void audit(String workspaceId, String profileId, String callerUserId, String action, String linkId) {
        try {
            auditLogService.record(workspaceId, profileId, callerUserId, action, "ClientLink", linkId);
        } catch (RuntimeException e) {
            log.warn("crm.client_link.audit_write_failed action={}", action, e);
        }
    }
}
