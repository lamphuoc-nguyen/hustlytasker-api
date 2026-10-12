package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.ClientPageRequest;
import xyz.hustlytasker.crm.dto.response.ClientPageResponse;
import xyz.hustlytasker.crm.entity.ClientPage;
import xyz.hustlytasker.crm.entity.ClientPageKind;
import xyz.hustlytasker.crm.entity.ClientPageSection;
import xyz.hustlytasker.crm.repository.ClientPageRepository;
import xyz.hustlytasker.crm.service.ClientPageService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.List;

/**
 * V59 — "+ New page" on a project. Gates, tenant lookups and audit mirror {@link ClientLinkServiceImpl}; a LINKS
 * page's entries are checked with the same http(s) rule as the project's own links and kept as a JSON array.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientPageServiceImpl implements ClientPageService {

    /** Enough extra cards for a busy project; keeps the project header a row, not a wall. */
    static final int MAX_PAGES_PER_CLIENT = 20;
    private static final String ACTIVE_STATUS = "ACTIVE";
    private static final TypeReference<List<ClientPageRequest.Link>> LINKS_TYPE = new TypeReference<>() {
    };

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ProfileAccessService profileAccessService;
    private final EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final ClientPageRepository clientPageRepository;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final EditorClientScope editorClientScope;

    @Override
    @Transactional(readOnly = true)
    public List<ClientPageResponse> getPages(String callerUserId, String workspaceId, Integer clientId) {
        // An editor reads the pages of a project in their scope; writing stays admin.
        WorkspaceRole role = editorClientScope.requireMember(callerUserId, workspaceId);
        String profileId = profileIdOf(workspaceId);
        editorClientScope.requireVisible(callerUserId, workspaceId, role, profileId, clientId);
        loadClient(clientId, profileId);
        return clientPageRepository.findByProfileIdAndClientIdOrderByCreatedAtAsc(profileId, clientId).stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public ClientPageResponse createPage(String callerUserId, String workspaceId, Integer clientId,
                                         ClientPageRequest request) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        requireActive(loadClient(clientId, profileId));
        if (request.getKind() == null) {
            throw new AppException(ErrorCode.CRM_CLIENT_PAGE_INVALID);
        }
        if (clientPageRepository.countByProfileIdAndClientId(profileId, clientId) >= MAX_PAGES_PER_CLIENT) {
            throw new AppException(ErrorCode.CRM_CLIENT_PAGE_LIMIT);
        }
        ClientPage page = ClientPage.builder()
                .clientId(clientId)
                .profileId(profileId)
                .kind(request.getKind())
                .section(request.getSection() == null ? ClientPageSection.MANAGEMENT : request.getSection())
                .title(request.getTitle().trim())
                .content(contentOf(request.getKind(), request))
                .createdById(callerUserId)
                .updatedById(callerUserId)
                .build();
        ClientPage saved = clientPageRepository.save(page);
        audit(workspaceId, profileId, callerUserId, "crm.client_page_created", saved.getId());
        return toResponse(saved);
    }

    @Override
    @Transactional
    public ClientPageResponse updatePage(String callerUserId, String workspaceId, Integer clientId, String pageId,
                                         ClientPageRequest request) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        requireActive(loadClient(clientId, profileId));
        ClientPage page = clientPageRepository.findByIdAndProfileIdAndClientId(pageId, profileId, clientId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_PAGE_NOT_FOUND));
        page.setTitle(request.getTitle().trim());
        if (request.getSection() != null) {
            page.setSection(request.getSection());
        }
        page.setContent(contentOf(page.getKind(), request));
        page.setUpdatedById(callerUserId);
        ClientPage saved = clientPageRepository.saveAndFlush(page);
        audit(workspaceId, profileId, callerUserId, "crm.client_page_updated", pageId);
        return toResponse(saved);
    }

    @Override
    @Transactional
    public void deletePage(String callerUserId, String workspaceId, Integer clientId, String pageId) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        loadClient(clientId, profileId);
        ClientPage page = clientPageRepository.findByIdAndProfileIdAndClientId(pageId, profileId, clientId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_PAGE_NOT_FOUND));
        clientPageRepository.delete(page);
        audit(workspaceId, profileId, callerUserId, "crm.client_page_deleted", pageId);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /** A DOCUMENT keeps its HTML as given (the page sanitizes on render, as with the brief); LINKS become JSON. */
    private String contentOf(ClientPageKind kind, ClientPageRequest request) {
        if (kind == ClientPageKind.DOCUMENT) {
            return request.getContent() == null ? "" : request.getContent();
        }
        List<ClientPageRequest.Link> links = request.getLinks() == null ? List.of() : request.getLinks();
        List<ClientPageRequest.Link> clean = links.stream()
                .map(l -> ClientPageRequest.Link.builder()
                        .label(l.getLabel() == null ? "" : l.getLabel().trim())
                        .url(ClientLinkServiceImpl.validUrl(l.getUrl()))
                        .build())
                .toList();
        try {
            return objectMapper.writeValueAsString(clean);
        } catch (RuntimeException e) {
            throw new AppException(ErrorCode.CRM_CLIENT_PAGE_INVALID);
        }
    }

    private ClientPageResponse toResponse(ClientPage page) {
        List<ClientPageRequest.Link> links = List.of();
        String content = page.getContent();
        if (page.getKind() == ClientPageKind.LINKS) {
            try {
                links = content == null || content.isBlank() ? List.of() : objectMapper.readValue(content, LINKS_TYPE);
            } catch (RuntimeException e) {
                log.warn("crm.client_page.links_unreadable pageId={}", page.getId(), e);
            }
            content = "";
        }
        return ClientPageResponse.builder()
                .id(page.getId())
                .clientId(page.getClientId())
                .kind(page.getKind().name())
                .section(page.getSection().name())
                .title(page.getTitle())
                .content(content)
                .links(links)
                .createdById(page.getCreatedById())
                .updatedById(page.getUpdatedById())
                .createdAt(page.getCreatedAt())
                .updatedAt(page.getUpdatedAt())
                .build();
    }

    /** Same IDOR order, profile-admin rule and plan write lock as every ClientService write. */
    private String authorizeWrite(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = profileIdOf(workspaceId);
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        entitlementsService.assertWriteAllowed(profileId);
        return profileId;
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

    private void audit(String workspaceId, String profileId, String callerUserId, String action, String pageId) {
        try {
            auditLogService.record(workspaceId, profileId, callerUserId, action, "ClientPage", pageId);
        } catch (RuntimeException e) {
            log.warn("crm.client_page.audit_write_failed action={}", action, e);
        }
    }
}
