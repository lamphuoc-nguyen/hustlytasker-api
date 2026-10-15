package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.crm.dto.response.*;
import xyz.hustlytasker.crm.service.*;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.service.ProjectFolderService;
import xyz.hustlytasker.review.foldercopy.FolderStorageService;
import xyz.hustlytasker.tenant.access.EffectiveAccessService;
import xyz.hustlytasker.common.exception.*;
import xyz.hustlytasker.portal.audit.AuditLogService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;

/** One transaction per copy. The selected snapshot is the data copied; no parent row is written. */
@Service
@RequiredArgsConstructor
public class FolderCopyService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ProjectFolderService folders;
    private final ProjectFolderResourceService resources;
    private final ClientService projects;
    private final ClientLinkService projectLinks;
    private final ClientPageService projectPages;
    private final ClientContactServiceImpl contacts;
    private final FolderStorageService storage;
    private final EffectiveAccessService access;
    private final AuditLogService audit;

    public enum BriefMode { SKIP_IF_PRESENT, REPLACE }
    public enum VersionMode { ALL, LATEST }
    public record Selection(boolean brief, BriefMode briefMode, List<String> linkIds, List<String> pageIds,
                            List<String> contactIds, List<String> assetIds, VersionMode versionMode) {
        public Selection {
            briefMode=briefMode==null?BriefMode.SKIP_IF_PRESENT:briefMode;
            versionMode=versionMode==null?VersionMode.LATEST:versionMode;
            linkIds=ids(linkIds,50); pageIds=ids(pageIds,20); contactIds=ids(contactIds,200); assetIds=ids(assetIds,200);
        }
        private static List<String> ids(List<String> values,int cap) {
            if(values==null) return List.of();
            if(values.size()>cap || values.stream().anyMatch(v->v==null || v.isBlank() || v.length()>100)
                    || new HashSet<>(values).size()!=values.size()) throw denied();
            return values.stream().sorted().toList();
        }
    }
    public record ApplyRequest(Selection selection, String sourceHash) {}
    public record Source(ClientBriefResponse brief, List<ClientLinkResponse> links, List<ClientPageResponse> pages,
                         List<ClientContactResponse> contacts, List<FolderStorageService.Asset> files) {}
    public record Catalog(Source source, boolean briefAllowed, boolean linksAllowed, boolean pagesAllowed,
                          boolean contactsAllowed, boolean filesAllowed) {}
    public record Item(String section,String sourceId,String targetId,String outcome) {}
    public record Result(String operationId,String status,String sourceHash,List<Item> items) {}
    public record Preview(String operationId,String sourceHash,List<Item> items) {}

    @Transactional(readOnly=true)
    public Catalog catalog(String caller,String ws,String id) {
        var f=folders.requireReadable(caller,ws,id);
        boolean brief=allowed(()->{resources.requireEdit(caller,f,ProjectEditGuard.EditKind.BRIEF); return true;});
        boolean links=allowed(()->{resources.requireEdit(caller,f,ProjectEditGuard.EditKind.LINKS); return true;});
        boolean pages=allowed(()->{resources.requirePageWrite(caller,f); return true;});
        boolean contact=allowed(()->{resources.requireEdit(caller,f,ProjectEditGuard.EditKind.CONTACTS); return true;});
        boolean files=access.effective(caller,ws).isOwner() || !"MEMBER".equals(access.effective(caller,ws).role().name());
        // Use existing source readers; an edit/view grant never silently opens another source section.
        return new Catalog(new Source(brief?projects.getBrief(caller,ws,f.getClientId()):null,
                links?projectLinks.getLinks(caller,ws,f.getClientId()):List.of(),
                pages?projectPages.getPages(caller,ws,f.getClientId()):List.of(),
                contact?contacts.listContacts(caller,ws,f.getClientId(),null,false):List.of(),
                files?storage.parentAssets(caller,ws,f.getClientId()):List.of()),brief,links,pages,contact,files);
    }
    private static boolean allowed(Supplier<Boolean> check) { try { return check.get(); } catch(AppException e) { return false; } }

    private void targetRights(String caller,ProjectFolder f,Selection s) {
        resources.requireActive(f);
        if(s.brief()) resources.requireEdit(caller,f,ProjectEditGuard.EditKind.BRIEF);
        if(!s.linkIds().isEmpty()) resources.requireEdit(caller,f,ProjectEditGuard.EditKind.LINKS);
        if(!s.contactIds().isEmpty()) resources.requireEdit(caller,f,ProjectEditGuard.EditKind.CONTACTS);
        if(!s.pageIds().isEmpty()) resources.requirePageWrite(caller,f);
        if(!s.assetIds().isEmpty()) storage.parentAssets(caller,f.getWorkspaceId(),f.getClientId());
    }
    private Source source(String caller,ProjectFolder f,Selection s) {
        targetRights(caller,f,s);
        String ws=f.getWorkspaceId(); Integer project=f.getClientId();
        return new Source(s.brief()?projects.getBrief(caller,ws,project):null,
                s.linkIds().isEmpty()?List.of():select(projectLinks.getLinks(caller,ws,project),s.linkIds(),ClientLinkResponse::getId),
                s.pageIds().isEmpty()?List.of():select(projectPages.getPages(caller,ws,project),s.pageIds(),ClientPageResponse::getId),
                s.contactIds().isEmpty()?List.of():select(contacts.listContacts(caller,ws,project,null,false),s.contactIds(),ClientContactResponse::getId),
                s.assetIds().isEmpty()?List.of():select(storage.parentAssets(caller,ws,project),s.assetIds(),FolderStorageService.Asset::id));
    }
    private static <T> List<T> select(List<T> source,List<String> ids,Function<T,String> key) {
        Map<String,T> byId=new HashMap<>(); for(T item:source) byId.put(key.apply(item),item);
        return ids.stream().map(id->{T item=byId.get(id); if(item==null) throw denied(); return item;}).toList();
    }

    @Transactional
    public Preview preview(String caller,String ws,String id,Selection s) {
        if(s==null) throw denied();
        var f=folders.lockForContent(caller,ws,id); Source source=source(caller,f,s);
        String operation=UUID.randomUUID().toString(),sourceHash=hash(mapper.writeValueAsString(source));
        insertOperation(operation,caller,f,"preview:"+operation,s,sourceHash,"PREVIEWED");
        return new Preview(operation,sourceHash,predictions(f,s,source));
    }
    private List<Item> predictions(ProjectFolder f,Selection s,Source source) {
        List<Item> items=new ArrayList<>();
        if(s.brief()) items.add(new Item("BRIEF",f.getClientId().toString(),f.getId(),
                s.briefMode()==BriefMode.SKIP_IF_PRESENT && hasText(resources.brief(f).getBrief())?"SKIPPED_TARGET_HAS_CONTENT":"COPY"));
        source.links().forEach(l->items.add(new Item("LINK",l.getId(),null,"COPY")));
        source.pages().forEach(p->items.add(new Item("PAGE",p.getId(),null,"COPY")));
        source.contacts().forEach(c->items.add(new Item("CONTACT",c.getId(),null,"COPY")));
        source.files().forEach(a->items.add(new Item("FILE",a.id(),null,(s.versionMode()==VersionMode.ALL?a.allVersionsReady():a.ready())?"COPY":"SKIPPED_NOT_READY")));
        return items;
    }

    @Transactional
    public Result apply(String caller,String ws,String id,String key,ApplyRequest request) {
        if(key==null || key.isBlank() || key.length()>160 || request==null || request.selection()==null || request.sourceHash()==null) throw denied();
        var f=folders.lockForContent(caller,ws,id); Selection s=request.selection();
        // Serialize keys across different folders too. Folder-first lock order is shared by every copy path.
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,"folder-copy:"+ws+":"+caller+":"+key);
        targetRights(caller,f,s);
        var prior=jdbc.queryForList("SELECT id,\"projectFolderId\",\"selectionHash\" FROM \"FolderCopyOperation\" WHERE \"workspaceId\"=? AND \"requestedById\"=? AND \"idempotencyKey\"=?",ws,caller,key);
        String selectionHash=hash(mapper.writeValueAsString(s));
        if(!prior.isEmpty()) {
            var row=prior.getFirst();
            if(!id.equals(row.get("projectFolderId")) || !selectionHash.equals(row.get("selectionHash"))) throw new AppException(ErrorCode.FOLDER_COPY_KEY_REUSED);
            // Do not require an unchanged source on retry: a committed operation must not be duplicated after a lost response.
            return result((String)row.get("id"));
        }
        Source source=source(caller,f,s); String sourceHash=hash(mapper.writeValueAsString(source));
        if(!sourceHash.equals(request.sourceHash())) throw new AppException(ErrorCode.FOLDER_COPY_SOURCE_CHANGED);
        if(resources.links(f).size()+source.links().size()>50) throw new AppException(ErrorCode.CRM_CLIENT_LINK_LIMIT);
        if(resources.pages(f).size()+source.pages().size()>20) throw new AppException(ErrorCode.CRM_CLIENT_PAGE_LIMIT);
        String op=UUID.randomUUID().toString(); insertOperation(op,caller,f,key,s,sourceHash,"APPLYING");
        if(s.brief()) {
            var before=resources.brief(f);
            if(s.briefMode()==BriefMode.SKIP_IF_PRESENT && hasText(before.getBrief())) {
                item(op,"BRIEF",f.getClientId().toString(),id,"SKIPPED_TARGET_HAS_CONTENT",null,null);
            } else {
                jdbc.update("INSERT INTO \"ProjectFolderBrief\" (\"projectFolderId\",\"workspaceId\",content,revision,\"updatedById\",\"copiedFromClientId\",\"copyOperationId\") VALUES (?,?,?,1,?,?,?) ON CONFLICT (\"projectFolderId\") DO UPDATE SET content=excluded.content,revision=\"ProjectFolderBrief\".revision+1,\"updatedById\"=excluded.\"updatedById\",\"updatedAt\"=CURRENT_TIMESTAMP,\"copiedFromClientId\"=excluded.\"copiedFromClientId\",\"copyOperationId\"=excluded.\"copyOperationId\"",
                        id,ws,source.brief().getBrief(),caller,f.getClientId(),op);
                item(op,"BRIEF",f.getClientId().toString(),id,"COPIED",fingerprint("BRIEF",id),mapper.writeValueAsString(before));
            }
        }
        for(var link:source.links()) {
            String target=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO \"ProjectFolderLink\" (id,\"projectFolderId\",\"workspaceId\",url,label,access,\"createdById\",\"copiedFromLinkId\",\"copyOperationId\") VALUES (?,?,?,?,?,?,?,?,?)",
                    target,id,ws,link.getUrl(),link.getLabel(),link.getAccess(),caller,link.getId(),op);
            item(op,"LINK",link.getId(),target,"COPIED",fingerprint("LINK",target),null);
        }
        for(var page:source.pages()) {
            String target=UUID.randomUUID().toString();
            String content="LINKS".equals(page.getKind())?mapper.writeValueAsString(page.getLinks()):page.getContent();
            jdbc.update("INSERT INTO \"ProjectFolderPage\" (id,\"projectFolderId\",\"workspaceId\",kind,section,title,content,\"createdById\",\"updatedById\",\"copiedFromPageId\",\"copyOperationId\") VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    target,id,ws,page.getKind(),page.getSection(),page.getTitle(),content,caller,caller,page.getId(),op);
            item(op,"PAGE",page.getId(),target,"COPIED",fingerprint("PAGE",target),null);
        }
        for(var contact:source.contacts()) {
            String target=contacts.copyFolderContact(caller,ws,id,contact,op);
            item(op,"CONTACT",contact.getId(),target,"COPIED",fingerprint("CONTACT",target),null);
        }
        if(!s.assetIds().isEmpty()) {
            Map<String,String> hashes=new HashMap<>(); source.files().forEach(a->hashes.put(a.id(),a.hash()));
            for(var copied:storage.copyAssets(caller,ws,id,s.assetIds(),s.versionMode()==VersionMode.ALL,hashes)) {
                item(op,"FILE",copied.sourceId(),copied.targetId(),copied.outcome(),copied.hash(),null);
            }
        }
        jdbc.update("UPDATE \"FolderCopyOperation\" SET status='APPLIED',\"appliedAt\"=CURRENT_TIMESTAMP,\"afterSnapshot\"=folder_transition_snapshot(?) WHERE id=?",id,op);
        audit.record(ws,resources.profile(ws),caller,"crm.folder_content_copied","FolderCopyOperation",op);
        return result(op);
    }

    @Transactional
    public Result revert(String caller,String ws,String id,String op) {
        var f=folders.lockForContent(caller,ws,id);
        var operations=jdbc.queryForList("SELECT * FROM \"FolderCopyOperation\" WHERE id=? AND \"workspaceId\"=? AND \"projectFolderId\"=? FOR UPDATE",op,ws,id);
        if(operations.isEmpty()) throw ProjectFolderResourceService.missing();
        var operation=operations.getFirst();
        if(!caller.equals(operation.get("requestedById")) && !access.effective(caller,ws).isOwner()) throw denied();
        if(!"APPLIED".equals(operation.get("status"))) throw new AppException(ErrorCode.FOLDER_COPY_NOT_REVERTIBLE);
        Selection selection=mapper.readValue(operation.get("selection").toString(),Selection.class); targetRights(caller,f,selection);
        for(var row:jdbc.queryForList("SELECT * FROM \"FolderCopyItem\" WHERE \"operationId\"=? AND outcome='COPIED' ORDER BY section,\"targetId\"",op)) {
            String section=(String)row.get("section"),target=(String)row.get("targetId"),copiedHash=(String)row.get("copiedHash");
            boolean restored=false;
            if("FILE".equals(section)) restored=storage.revertAsset(caller,ws,id,target,copiedHash);
            else {
                lockTarget(section,target);
                if(Objects.equals(copiedHash,fingerprint(section,target))) {
                switch(section) {
                    case "BRIEF" -> {
                        var before=mapper.readValue(row.get("beforeContent").toString(),ClientBriefResponse.class);
                        jdbc.update("UPDATE \"ProjectFolderBrief\" SET content=?,revision=revision+1,\"updatedById\"=?,\"updatedAt\"=CURRENT_TIMESTAMP,\"copyOperationId\"=NULL,\"copiedFromClientId\"=NULL WHERE \"projectFolderId\"=?",before.getBrief(),caller,target); restored=true;
                    }
                    case "LINK", "PAGE" -> {
                        jdbc.update("UPDATE \""+(section.equals("LINK")?"ProjectFolderLink":"ProjectFolderPage")+"\" SET \"deletedAt\"=CURRENT_TIMESTAMP,\"updatedAt\"=CURRENT_TIMESTAMP WHERE id=?",target); restored=true;
                    }
                    case "CONTACT" -> {
                        // An invite is a meaningful use even if contact details were not edited. Never revoke it as a side effect of undo.
                        Integer uses=jdbc.queryForObject("SELECT count(*) FROM \"ClientInvite\" WHERE \"contactId\"=?",Integer.class,target);
                        if(uses!=null && uses==0) { jdbc.update("UPDATE \"ClientContact\" SET \"archivedAt\"=CURRENT_TIMESTAMP,\"updatedAt\"=CURRENT_TIMESTAMP WHERE id=?",target); restored=true; }
                    }
                    default -> throw denied();
                }
                }
            }
            jdbc.update("UPDATE \"FolderCopyItem\" SET outcome=? WHERE id=?",restored?"REVERTED":"KEPT_MODIFIED",row.get("id"));
        }
        jdbc.update("UPDATE \"FolderCopyOperation\" SET status='REVERTED',\"revertedAt\"=CURRENT_TIMESTAMP,\"revertedById\"=?,\"afterSnapshot\"=folder_transition_snapshot(?) WHERE id=?",caller,id,op);
        capture(caller,f,op,"AFTER_REVERT");
        audit.record(ws,resources.profile(ws),caller,"crm.folder_copy_reverted","FolderCopyOperation",op);
        return result(op);
    }

    @Transactional
    public void activate(String caller,String ws,String id) {
        folders.requireSetup(caller,ws,id,false); var f=folders.lockForContent(caller,ws,id); resources.requireActive(f);
        if("INDEPENDENT".equals(f.getResourceMode())) throw new AppException(ErrorCode.PROJECT_FOLDER_ALREADY_ACTIVATED);
        String run=UUID.randomUUID().toString(); capture(caller,f,run,"BEFORE_ACTIVATE");
        // Existing invitations retain precisely the original task/contact audience, including legacy shared originals.
        jdbc.update("""
                INSERT INTO "FolderExistingInvite" ("projectFolderId","inviteId","taskId","contactId","workspaceId")
                SELECT ?,i.id,t.id,c.id,? FROM "ClientInvite" i JOIN "Task" t ON t.id=i."taskId"
                JOIN "ClientContact" c ON c.id=i."contactId" JOIN "Client" p ON p.id=t."clientId"
                WHERE t."projectFolderId"=? AND t."workspaceId"=? AND i."workspaceId"=? AND i."revokedAt" IS NULL
                  AND c."archivedAt" IS NULL AND c."projectFolderId" IS NULL AND (c."workspaceId" IS NULL OR c."workspaceId"=?)
                  AND c."clientId"=coalesce(p."parentId",p.id) AND (c."projectId" IS NULL OR c."projectId"=p.id)
                ON CONFLICT DO NOTHING
                """,id,ws,id,ws,ws,ws);
        folders.changeResourceMode(caller,ws,id,true); capture(caller,f,run,"AFTER_ACTIVATE");
    }
    @Transactional
    public void activateEmpty(String caller,String ws,List<String> ids) {
        if(ids==null || ids.isEmpty() || ids.size()>100 || new HashSet<>(ids).size()!=ids.size()) throw denied();
        for(String id:ids.stream().sorted().toList()) {
            folders.requireSetup(caller,ws,id,false); var f=folders.lockForContent(caller,ws,id);
            Integer content=jdbc.queryForObject("""
                    SELECT (SELECT count(*) FROM "ProjectFolderBrief" WHERE "projectFolderId"=? AND coalesce(content,'')<>'')
                     +(SELECT count(*) FROM "ProjectFolderLink" WHERE "projectFolderId"=? AND "deletedAt" IS NULL)
                     +(SELECT count(*) FROM "ProjectFolderPage" WHERE "projectFolderId"=? AND "deletedAt" IS NULL)
                     +(SELECT count(*) FROM "ClientContact" WHERE "projectFolderId"=? AND "archivedAt" IS NULL)
                     +(SELECT count(*) FROM "ReviewFolder" WHERE "projectFolderId"=? AND "deletedAt" IS NULL)
                    """,Integer.class,id,id,id,id,id);
            if(content!=null && content>0) throw new AppException(ErrorCode.FOLDER_COPY_NOT_PERMITTED);
            activate(caller,ws,id);
        }
    }
    @Transactional
    public void deactivate(String caller,String ws,String id) {
        folders.requireSetup(caller,ws,id,true); var f=folders.lockForContent(caller,ws,id);
        folders.changeResourceMode(caller,ws,id,false); capture(caller,f,UUID.randomUUID().toString(),"AFTER_REVERT");
    }
    @Transactional
    public List<Map<String,Object>> inventory(String caller,String ws,String id) {
        // Inventory contains counts of all folder tasks and shared endpoints, so limit it to the setup administrators.
        folders.requireSetup(caller,ws,id,false);
        return jdbc.queryForList("SELECT id,phase,counts::text,manifest::text,\"createdAt\" FROM \"FolderTransitionInventory\" WHERE \"workspaceId\"=? AND \"projectFolderId\"=? ORDER BY \"createdAt\",id",ws,id);
    }
    private void capture(String caller,ProjectFolder f,String run,String phase) {
        jdbc.update("INSERT INTO \"FolderTransitionInventory\" (id,\"runKey\",phase,\"projectFolderId\",\"workspaceId\",\"clientId\",counts,manifest,\"capturedById\") SELECT ?,?,?,?,?,?,s->'counts',s->'manifest',? FROM (SELECT folder_transition_snapshot(?) s) x ON CONFLICT DO NOTHING",
                UUID.randomUUID().toString(),run,phase,f.getId(),f.getWorkspaceId(),f.getClientId(),caller,f.getId());
    }
    private void insertOperation(String id,String caller,ProjectFolder f,String key,Selection selection,String sourceHash,String status) {
        String json=mapper.writeValueAsString(selection);
        jdbc.update("INSERT INTO \"FolderCopyOperation\" (id,\"workspaceId\",\"projectFolderId\",\"sourceClientId\",\"requestedById\",\"idempotencyKey\",\"selectionHash\",\"sourceHash\",selection,status,\"beforeSnapshot\") VALUES (?,?,?,?,?,?,?,?,?::jsonb,?,folder_transition_snapshot(?))",
                id,f.getWorkspaceId(),f.getId(),f.getClientId(),caller,key,hash(json),sourceHash,json,status,f.getId());
    }
    private void item(String op,String section,String source,String target,String outcome,String copiedHash,String before) {
        jdbc.update("INSERT INTO \"FolderCopyItem\" (id,\"operationId\",section,\"sourceId\",\"targetId\",outcome,\"copiedHash\",\"beforeContent\") VALUES (?,?,?,?,?,?,?,?::jsonb)",
                UUID.randomUUID().toString(),op,section,source,target,outcome,copiedHash,before);
    }
    private Result result(String op) {
        var row=jdbc.queryForMap("SELECT status,\"sourceHash\" FROM \"FolderCopyOperation\" WHERE id=?",op);
        var items=jdbc.queryForList("SELECT section,\"sourceId\",\"targetId\",outcome FROM \"FolderCopyItem\" WHERE \"operationId\"=? ORDER BY section,\"sourceId\"",op)
                .stream().map(i->new Item((String)i.get("section"),(String)i.get("sourceId"),(String)i.get("targetId"),(String)i.get("outcome"))).toList();
        return new Result(op,(String)row.get("status"),(String)row.get("sourceHash"),items);
    }
    private String fingerprint(String section,String id) {
        String table=switch(section) {case "BRIEF"->"ProjectFolderBrief";case "LINK"->"ProjectFolderLink";case "PAGE"->"ProjectFolderPage";case "CONTACT"->"ClientContact";default->throw denied();};
        String key=section.equals("BRIEF")?"projectFolderId":"id";
        var hashes=jdbc.queryForList("SELECT md5(to_jsonb(t)::text) FROM \""+table+"\" t WHERE \""+key+"\"=?",String.class,id);
        return hashes.isEmpty()?null:hashes.getFirst();
    }
    private void lockTarget(String section,String id) {
        String table=switch(section) {case "BRIEF"->"ProjectFolderBrief";case "LINK"->"ProjectFolderLink";case "PAGE"->"ProjectFolderPage";case "CONTACT"->"ClientContact";default->throw denied();};
        String key=section.equals("BRIEF")?"projectFolderId":"id";
        jdbc.queryForList("SELECT \""+key+"\" FROM \""+table+"\" WHERE \""+key+"\"=? FOR UPDATE",String.class,id);
    }
    private static boolean hasText(String value) {return value!=null && !value.isBlank();}
    private static AppException denied() {return new AppException(ErrorCode.FOLDER_COPY_NOT_PERMITTED);}
    private static String hash(String value) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }
}
