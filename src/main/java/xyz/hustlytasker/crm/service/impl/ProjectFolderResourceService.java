package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.*;
import xyz.hustlytasker.crm.dto.response.*;
import xyz.hustlytasker.crm.entity.ClientPageKind;
import xyz.hustlytasker.crm.entity.ClientPageSection;
import xyz.hustlytasker.crm.service.BriefRevisionConflictException;
import xyz.hustlytasker.review.foldercopy.FolderStorageService;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.service.ProjectFolderService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

/** Folder-owned data only. PENDING never returns staged copies; the client labels the parent's existing cards. */
@Service
@RequiredArgsConstructor
public class ProjectFolderResourceService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ProjectFolderService folders;
    private final ProjectEditGuard edits;
    private final ClientContactServiceImpl contacts;
    private final FolderStorageService storage;
    private final EditorClientScope editorScope;
    private final WorkspaceRepository workspaces;
    private final ClientRepository clients;
    private final WorkspaceAccessService workspaceAccess;
    private final ProfileAccessService profileAccess;
    private final EntitlementsService entitlements;
    private final AuditLogService audit;

    public record Resources(String mode, String projectFolderId, Integer clientId, ClientBriefResponse brief,
                            List<ClientLinkResponse> links, List<ClientPageResponse> pages,
                            boolean contactsVisible, List<ClientContactResponse> contacts,
                            String storageRootId, boolean parentReadable, boolean briefVisible, boolean linksVisible,
                            boolean pagesVisible, boolean filesVisible) {}

    @Transactional(readOnly = true)
    public Resources resources(String caller, String ws, String id) {
        ProjectFolder f = folders.requireReadable(caller, ws, id);
        WorkspaceRole role = editorScope.requireMember(caller, ws);
        boolean showContacts = role != WorkspaceRole.MEMBER || edits.canEdit(caller, ws, ProjectEditGuard.EditKind.CONTACTS, f.getClientId());
        boolean team = folders.canReadTeamContent(caller,ws,id);
        boolean showBrief = team || edits.canEdit(caller,ws,ProjectEditGuard.EditKind.BRIEF,f.getClientId());
        boolean showLinks = team || edits.canEdit(caller,ws,ProjectEditGuard.EditKind.LINKS,f.getClientId());
        boolean parentReadable;
        try { editorScope.requireVisible(caller, ws, role, profile(ws), f.getClientId()); parentReadable = true; }
        catch (AppException denied) { parentReadable = false; }
        if (!"INDEPENDENT".equals(f.getResourceMode())) {
            return new Resources("PENDING", id, f.getClientId(), null, List.of(), List.of(), showContacts, List.of(), null, parentReadable,showBrief,showLinks,team,team);
        }
        return new Resources("INDEPENDENT", id, f.getClientId(), showBrief?brief(f):null, showLinks?links(f):List.of(), team?pages(f):List.of(), showContacts,
                showContacts ? contacts.listFolderContacts(caller, ws, id, false) : List.of(), team?storage.existingRoot(ws, id):null, parentReadable,showBrief,showLinks,team,team);
    }

    @Transactional(readOnly = true)
    public ClientBriefResponse getBrief(String caller, String ws, String id) {
        ProjectFolder f=folders.requireReadable(caller,ws,id); requireRead(caller,f,ProjectEditGuard.EditKind.BRIEF); independent(f); return brief(f);
    }

    @Transactional
    public ClientBriefResponse saveBrief(String caller, String ws, String id, SetClientBriefRequest request) {
        ProjectFolder f=folders.lockForContent(caller,ws,id); independent(f);
        requireEdit(caller,f,ProjectEditGuard.EditKind.BRIEF);
        ClientBriefResponse current=brief(f);
        if (request.getBaseRevision()==null || request.getBaseRevision()!=current.getRevision()) throw new BriefRevisionConflictException(current);
        jdbc.update("INSERT INTO \"ProjectFolderBrief\" (\"projectFolderId\",\"workspaceId\") VALUES (?,?) ON CONFLICT DO NOTHING",id,ws);
        int changed=jdbc.update("UPDATE \"ProjectFolderBrief\" SET content=?,revision=revision+1,\"updatedById\"=?,\"updatedAt\"=CURRENT_TIMESTAMP WHERE \"projectFolderId\"=? AND \"workspaceId\"=? AND revision=?",
                request.getBrief(),caller,id,ws,request.getBaseRevision());
        if(changed!=1) throw new BriefRevisionConflictException(brief(f));
        audit.record(ws,profile(ws),caller,"crm.folder_brief_updated","ProjectFolder",id);
        return brief(f);
    }

    @Transactional(readOnly = true)
    public List<ClientLinkResponse> getLinks(String caller,String ws,String id) {
        ProjectFolder f=folders.requireReadable(caller,ws,id); requireRead(caller,f,ProjectEditGuard.EditKind.LINKS); independent(f); return links(f);
    }

    @Transactional
    public ClientLinkResponse saveLink(String caller,String ws,String id,String linkId,ClientLinkRequest request) {
        ProjectFolder f=folders.lockForContent(caller,ws,id); independent(f); requireEdit(caller,f,ProjectEditGuard.EditKind.LINKS);
        String url=ClientLinkServiceImpl.validUrl(request.getUrl());
        if(linkId==null) {
            if(links(f).size()>=50) throw new AppException(ErrorCode.CRM_CLIENT_LINK_LIMIT);
            linkId=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO \"ProjectFolderLink\" (id,\"projectFolderId\",\"workspaceId\",url,label,access,\"createdById\") VALUES (?,?,?,?,?,?,?)",
                    linkId,id,ws,url,request.getLabel().trim(),request.getAccess().name(),caller);
        } else if(jdbc.update("UPDATE \"ProjectFolderLink\" SET url=?,label=?,access=?,\"updatedAt\"=CURRENT_TIMESTAMP WHERE id=? AND \"projectFolderId\"=? AND \"workspaceId\"=? AND \"deletedAt\" IS NULL",
                url,request.getLabel().trim(),request.getAccess().name(),linkId,id,ws)!=1) throw missing();
        String savedId=linkId;
        audit.record(ws,profile(ws),caller,"crm.folder_link_saved","ProjectFolderLink",linkId);
        return links(f).stream().filter(l->l.getId().equals(savedId)).findFirst().orElseThrow(ProjectFolderResourceService::missing);
    }

    @Transactional
    public void deleteLink(String caller,String ws,String id,String linkId) {
        ProjectFolder f=folders.lockForContent(caller,ws,id); independent(f); requireEdit(caller,f,ProjectEditGuard.EditKind.LINKS);
        if(jdbc.update("UPDATE \"ProjectFolderLink\" SET \"deletedAt\"=CURRENT_TIMESTAMP,\"updatedAt\"=CURRENT_TIMESTAMP WHERE id=? AND \"projectFolderId\"=? AND \"workspaceId\"=? AND \"deletedAt\" IS NULL",linkId,id,ws)!=1) throw missing();
        audit.record(ws,profile(ws),caller,"crm.folder_link_deleted","ProjectFolderLink",linkId);
    }

    @Transactional(readOnly = true)
    public List<ClientPageResponse> getPages(String caller,String ws,String id) {
        ProjectFolder f=folders.requireReadable(caller,ws,id); requireRead(caller,f,null); independent(f); return pages(f);
    }

    /** Preserve the existing custom-page policy: workspace and profile admins. D1 does not create a new page permission. */
    void requirePageWrite(String caller,ProjectFolder f) {
        workspaceAccess.verifyAccess(caller,f.getWorkspaceId(),WorkspaceRole.ADMIN);
        String profile=profile(f.getWorkspaceId()); profileAccess.verifyAccess(caller,profile,ProfileRole.ADMIN);
        entitlements.assertWriteAllowed(profile); requireActive(f);
    }

    @Transactional
    public ClientPageResponse savePage(String caller,String ws,String id,String pageId,ClientPageRequest request) {
        ProjectFolder f=folders.lockForContent(caller,ws,id); independent(f); requirePageWrite(caller,f);
        var existing=pages(f);
        ClientPageKind kind;
        if(pageId==null) {
            if(existing.size()>=20) throw new AppException(ErrorCode.CRM_CLIENT_PAGE_LIMIT);
            kind=request.getKind(); if(kind==null) throw new AppException(ErrorCode.CRM_CLIENT_PAGE_INVALID);
        } else {
            String target=pageId;
            kind=ClientPageKind.valueOf(existing.stream().filter(p->p.getId().equals(target)).findFirst().orElseThrow(ProjectFolderResourceService::missing).getKind());
        }
        String content=pageContent(kind,request);
        if(pageId==null) {
            pageId=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO \"ProjectFolderPage\" (id,\"projectFolderId\",\"workspaceId\",kind,section,title,content,\"createdById\",\"updatedById\") VALUES (?,?,?,?,?,?,?,?,?)",
                    pageId,id,ws,kind.name(),request.getSection()==null?"MANAGEMENT":request.getSection().name(),request.getTitle().trim(),content,caller,caller);
        } else {
            jdbc.update("UPDATE \"ProjectFolderPage\" SET title=?,content=?,section=coalesce(?,section),\"updatedById\"=?,\"updatedAt\"=CURRENT_TIMESTAMP WHERE id=? AND \"projectFolderId\"=? AND \"workspaceId\"=? AND \"deletedAt\" IS NULL",
                    request.getTitle().trim(),content,request.getSection()==null?null:request.getSection().name(),caller,pageId,id,ws);
        }
        String savedId=pageId;
        audit.record(ws,profile(ws),caller,"crm.folder_page_saved","ProjectFolderPage",pageId);
        return pages(f).stream().filter(p->p.getId().equals(savedId)).findFirst().orElseThrow(ProjectFolderResourceService::missing);
    }

    @Transactional
    public void deletePage(String caller,String ws,String id,String pageId) {
        ProjectFolder f=folders.lockForContent(caller,ws,id); independent(f); requirePageWrite(caller,f);
        if(jdbc.update("UPDATE \"ProjectFolderPage\" SET \"deletedAt\"=CURRENT_TIMESTAMP,\"updatedAt\"=CURRENT_TIMESTAMP WHERE id=? AND \"projectFolderId\"=? AND \"workspaceId\"=? AND \"deletedAt\" IS NULL",pageId,id,ws)!=1) throw missing();
        audit.record(ws,profile(ws),caller,"crm.folder_page_deleted","ProjectFolderPage",pageId);
    }

    String profile(String ws) { return workspaces.findById(ws).orElseThrow(()->new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED)).getProfileId(); }
    void requireRead(String caller,ProjectFolder f,ProjectEditGuard.EditKind kind) {
        if (!folders.canReadTeamContent(caller,f.getWorkspaceId(),f.getId())
                && (kind==null || !edits.canEdit(caller,f.getWorkspaceId(),kind,f.getClientId()))) throw missing();
    }
    void requireEdit(String caller,ProjectFolder f,ProjectEditGuard.EditKind kind) {
        edits.requireEdit(caller,f.getWorkspaceId(),kind,List.of(f.getClientId())); requireActive(f);
    }
    void requireActive(ProjectFolder f) {
        var c=clients.findByIdAndProfileId(f.getClientId(),profile(f.getWorkspaceId())).orElseThrow(ProjectFolderResourceService::missing);
        if(!"ACTIVE".equals(c.getStatus())) throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
    }
    static void independent(ProjectFolder f) { if(!"INDEPENDENT".equals(f.getResourceMode())) throw new AppException(ErrorCode.PROJECT_FOLDER_NOT_ACTIVATED); }
    static AppException missing() { return new AppException(ErrorCode.PROJECT_FOLDER_RESOURCE_NOT_FOUND); }
    static LocalDateTime date(Object value) { return value instanceof Timestamp t?t.toLocalDateTime():(LocalDateTime)value; }

    ClientBriefResponse brief(ProjectFolder f) {
        var rows=jdbc.queryForList("SELECT * FROM \"ProjectFolderBrief\" WHERE \"projectFolderId\"=? AND \"workspaceId\"=?",f.getId(),f.getWorkspaceId());
        var b=ClientBriefResponse.builder().clientId(f.getClientId()).workspaceId(f.getWorkspaceId()).revision(0);
        if(!rows.isEmpty()) { var r=rows.getFirst(); b.brief((String)r.get("content")).revision(((Number)r.get("revision")).longValue()).updatedAt(date(r.get("updatedAt"))).updatedById((String)r.get("updatedById")); }
        return b.build();
    }
    List<ClientLinkResponse> links(ProjectFolder f) {
        return jdbc.queryForList("SELECT * FROM \"ProjectFolderLink\" WHERE \"projectFolderId\"=? AND \"workspaceId\"=? AND \"deletedAt\" IS NULL ORDER BY \"sortOrder\",\"createdAt\",id",f.getId(),f.getWorkspaceId())
                .stream().map(r->ClientLinkResponse.builder().id((String)r.get("id")).clientId(f.getClientId()).url((String)r.get("url")).label((String)r.get("label")).access((String)r.get("access")).createdAt(date(r.get("createdAt"))).updatedAt(date(r.get("updatedAt"))).build()).toList();
    }
    List<ClientPageResponse> pages(ProjectFolder f) {
        return jdbc.queryForList("SELECT * FROM \"ProjectFolderPage\" WHERE \"projectFolderId\"=? AND \"workspaceId\"=? AND \"deletedAt\" IS NULL ORDER BY \"createdAt\",id",f.getId(),f.getWorkspaceId()).stream().map(r->{
            boolean links="LINKS".equals(r.get("kind"));
            List<ClientPageRequest.Link> values=links?mapper.readValue(Objects.toString(r.get("content"),"[]"),new TypeReference<List<ClientPageRequest.Link>>(){}):List.of();
            return ClientPageResponse.builder().id((String)r.get("id")).clientId(f.getClientId()).kind((String)r.get("kind")).section((String)r.get("section")).title((String)r.get("title")).content(links?"":(String)r.get("content")).links(values)
                    .createdById((String)r.get("createdById")).updatedById((String)r.get("updatedById")).createdAt(date(r.get("createdAt"))).updatedAt(date(r.get("updatedAt"))).build();
        }).toList();
    }
    String pageContent(ClientPageKind kind,ClientPageRequest request) {
        if(kind==ClientPageKind.DOCUMENT) return Objects.toString(request.getContent(),"");
        return mapper.writeValueAsString((request.getLinks()==null?List.<ClientPageRequest.Link>of():request.getLinks()).stream()
                .map(l->ClientPageRequest.Link.builder().label(Objects.toString(l.getLabel(),"").trim()).url(ClientLinkServiceImpl.validUrl(l.getUrl())).build()).toList());
    }
}
