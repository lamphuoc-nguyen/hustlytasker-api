package xyz.hustlytasker.task.resource;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import xyz.hustlytasker.common.exception.*;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskResourceFormat;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.billing.service.EntitlementsService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

@Service
@RequiredArgsConstructor
public class TaskResourceService {
    public static final Set<String> SLOTS=Set.of("RAW_FOOTAGE","BROLLS","COLLECT_FILES","SUBMISSION_FOLDER","REFERENCES","SCRIPT");
    private static final Set<String> KINDS=Set.of("URL","FILE","LIBRARY_ASSET","LIBRARY_FOLDER");
    private final JdbcTemplate db;
    private final TaskAccessGuard guard;
    private final EntitlementsService entitlements;
    private final ResourceFileLookup storage;
    private final TaskRepository tasks;
    // Start gate (V107): GET /tasks/{id}/resources is task content — closed to the assigned editor until Start.
    private final xyz.hustlytasker.task.util.StartGate startGate;

    // URL is the existing wire/storage kind for typed content, including free text.
    // Consumers must only make actual http(s) URLs clickable; this service never fetches the value.
    public record Input(String slot,String kind,String url,String resourceFileId,String libraryAssetId,String libraryFolderId,String label) {}
    public record Item(String id,String taskId,String slot,String kind,String url,String resourceFileId,String libraryAssetId,
                       String libraryFolderId,String label,int sortOrder,ResourceFileLookup.FileInfo file,boolean available) {}
    private record Row(String id,String taskId,String slot,String kind,String url,String fileId,String assetId,String folderId,String label,int sortOrder) {}
    private Row row(ResultSet r,int ignored) throws SQLException {return new Row(r.getString("id"),r.getString("taskId"),r.getString("slot"),r.getString("kind"),r.getString("url"),r.getString("resourceFileId"),r.getString("libraryAssetId"),r.getString("libraryFolderId"),r.getString("label"),r.getInt("sortOrder"));}

    @Transactional(readOnly=true)
    public List<Item> list(String caller,String taskId) {
        var ctx=guard.loadTaskForCaller(caller,taskId,WorkspaceRole.MEMBER);
        startGate.requireOpen(ctx,caller);
        return visibleItems(caller,ctx.task());
    }
    private List<Item> visibleItems(String caller,Task task) {
        return rows(task).stream().map(r->response(caller,task,r)).toList();
    }
    private List<Row> rows(Task t) {return db.query("SELECT * FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND \"workspaceId\"=? ORDER BY slot,\"sortOrder\",\"createdAt\",id",this::row,t.getId(),t.getWorkspaceId());}
    private Item response(String caller,Task task,Row r) {
        return item(r,r.kind.equals("FILE")?storage.fileInfo(task.getWorkspaceId(),r.fileId):null,
            r.kind.startsWith("LIBRARY_")?storage.library(caller,task.getWorkspaceId(),r.kind,target(r)):null);
    }
    private static String target(Row r) {return r.kind.equals("LIBRARY_ASSET")?r.assetId:r.folderId;}
    private static Item item(Row r,ResourceFileLookup.FileInfo file,ResourceFileLookup.LibraryInfo library) {
        String url=r.url,label=r.label; boolean available=true;
        if (r.kind.equals("FILE")) {available=file!=null;if(label==null&&file!=null)label=file.fileName();}
        if (r.kind.startsWith("LIBRARY_")) {
            available=library!=null; url=library==null?null:library.url(); label=library==null?"Unavailable":library.label();
        }
        return new Item(r.id,r.taskId,r.slot,r.kind,url,r.fileId,r.assetId,r.folderId,label,r.sortOrder,file,available);
    }
    private Task write(String caller,String id) {
        Task task=guard.loadTaskForCaller(caller,id,WorkspaceRole.ADMIN).task();
        var ws=guard.loadActiveWorkspace(task.getWorkspaceId()); entitlements.assertWriteAllowed(ws.getProfileId());
        db.queryForList("SELECT id FROM \"Task\" WHERE id=? FOR UPDATE",String.class,id);
        db.update("UPDATE \"Task\" SET version=version+1 WHERE id=?",id);
        return task;
    }
    @Transactional
    public Item add(String caller,String taskId,Input input) {return insert(caller,write(caller,taskId),input);}
    /** Called inside task creation, after the task INSERT is flushed. Shared files stay one blob. */
    @Transactional
    public void addCreated(String caller,Task task,List<Input> inputs) {
        if(inputs==null)return;
        if(inputs.size()>120)throw limit();
        for(var input:inputs)insert(caller,task,input);
    }
    /**
     * "Duplicate task": called inside the copy's creation, after its INSERT is flushed — the source's items onto the copy, in
     * the same slots and order. {@code urls} = the URL items (the links group), {@code files} = the FILE and library items:
     * references to the SAME stored file / library item, never a new upload or a copied blob. A file or library item the
     * caller can no longer open from the source (not ready, deleted, out of their sight) is left behind, as the source's own
     * list shows it unavailable. The caller already read the source and passed the create's checks.
     */
    @Transactional
    public void copyCreated(String caller,Task source,Task target,boolean urls,boolean files) {
        if(!urls&&!files)return;
        Set<String> slots=new LinkedHashSet<>();
        for(var r:rows(source)) {
            boolean url=r.kind.equals("URL");
            if(url?!urls:!files)continue;
            if(!url&&!response(caller,source,r).available())continue;
            db.update("INSERT INTO \"TaskResourceItem\" (id,\"taskId\",\"workspaceId\",slot,kind,url,\"resourceFileId\",\"libraryAssetId\",\"libraryFolderId\",label,\"sortOrder\",\"createdById\") VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(),target.getId(),target.getWorkspaceId(),r.slot,r.kind,r.url,r.fileId,r.assetId,r.folderId,r.label,r.sortOrder,caller);
            slots.add(r.slot.equals("SCRIPT")?"REFERENCES":r.slot);
        }
        if(!slots.isEmpty())tasks.enableProperties(target.getId(),slots.toArray(String[]::new));
    }
    /** Preflight every batch row before creating tasks or sending assignment notifications. */
    @Transactional(noRollbackFor=AppException.class)
    public void validateCreated(String caller,Task task,List<Input> inputs,Map<String,String> legacy) {
        Map<String,Integer> counts=new HashMap<>();
        legacy.forEach((slot,value)->{if(value!=null&&!value.isBlank())counts.put(slot,1);});
        if(inputs==null)return;
        if(inputs.size()>120)throw limit();
        Set<String> files=new HashSet<>();
        for(var input:inputs) {
            validate(caller,task,input);
            if(input.kind.equals("FILE")&&!files.add(input.slot+":"+input.resourceFileId))continue;
            if(counts.merge(input.slot,1,Integer::sum)>20)throw limit();
        }
    }
    private Item insert(String caller,Task task,Input input) {
        validate(caller,task,input);
        // An upload retry can follow a lost attachment response. Reuse that immutable file's item.
        if(input.kind.equals("FILE")) {
            var existing=db.query("SELECT * FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND slot=? AND \"resourceFileId\"=?",this::row,task.getId(),input.slot,input.resourceFileId);
            if(!existing.isEmpty())return response(caller,task,existing.getFirst());
        }
        if(db.queryForObject("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND slot=?",Integer.class,task.getId(),input.slot)>=20)throw limit();
        String id=UUID.randomUUID().toString();
        int order=db.queryForObject("SELECT coalesce(max(\"sortOrder\"),-1)+1 FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND slot=?",Integer.class,task.getId(),input.slot);
        db.update("INSERT INTO \"TaskResourceItem\" (id,\"taskId\",\"workspaceId\",slot,kind,url,\"resourceFileId\",\"libraryAssetId\",\"libraryFolderId\",label,\"sortOrder\",\"createdById\") VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
            id,task.getId(),task.getWorkspaceId(),input.slot,input.kind,trim(input.url),input.resourceFileId,input.libraryAssetId,input.libraryFolderId,trim(input.label),order,caller);
        tasks.enableProperties(task.getId(),new String[]{input.slot.equals("SCRIPT")?"REFERENCES":input.slot});
        return response(caller,task,find(task,id));
    }
    @Transactional
    public Item update(String caller,String taskId,String itemId,Input input) {
        var task=write(caller,taskId);var old=find(task,itemId); validate(caller,task,input);
        if(!old.slot.equals(input.slot))throw invalid();
        db.update("UPDATE \"TaskResourceItem\" SET kind=?,url=?,\"resourceFileId\"=?,\"libraryAssetId\"=?,\"libraryFolderId\"=?,label=?,\"updatedAt\"=CURRENT_TIMESTAMP WHERE id=?",
            input.kind,trim(input.url),input.resourceFileId,input.libraryAssetId,input.libraryFolderId,trim(input.label),itemId);
        tasks.enableProperties(taskId,new String[]{input.slot.equals("SCRIPT")?"REFERENCES":input.slot});
        return response(caller,task,find(task,itemId));
    }
    @Transactional
    public void delete(String caller,String taskId,String itemId) {
        var task=write(caller,taskId);find(task,itemId);
        db.update("DELETE FROM \"TaskResourceItem\" WHERE id=?",itemId);
    }
    @Transactional
    public List<Item> order(String caller,String taskId,String slot,List<String> ids) {
        var task=write(caller,taskId);
        if(slot==null||!SLOTS.contains(slot)||ids==null||ids.size()>20||new HashSet<>(ids).size()!=ids.size())throw invalid();
        var existing=rows(task).stream().filter(r->r.slot.equals(slot)).map(Row::id).collect(java.util.stream.Collectors.toSet());
        if(!existing.equals(new HashSet<>(ids)))throw invalid();
        for(int i=0;i<ids.size();i++)db.update("UPDATE \"TaskResourceItem\" SET \"sortOrder\"=?,\"updatedAt\"=CURRENT_TIMESTAMP WHERE id=?",i,ids.get(i));
        return list(caller,taskId);
    }
    private Row find(Task task,String id) {return db.query("SELECT * FROM \"TaskResourceItem\" WHERE id=? AND \"taskId\"=? AND \"workspaceId\"=?",this::row,id,task.getId(),task.getWorkspaceId()).stream().findFirst().orElseThrow(TaskResourceService::invalid);}
    private void validate(String caller,Task task,Input i) {
        if(i==null||i.slot==null||i.kind==null||!SLOTS.contains(i.slot)||!KINDS.contains(i.kind)||i.label!=null&&i.label.length()>300)throw invalid();
        int payloads=(i.url==null?0:1)+(i.resourceFileId==null?0:1)+(i.libraryAssetId==null?0:1)+(i.libraryFolderId==null?0:1);
        if(payloads!=1)throw invalid();
        switch(i.kind) {
            case "URL" -> {if(i.url==null||i.url.isBlank()||i.url.length()>10000)throw invalid();}
            case "FILE" -> {if(i.resourceFileId==null)throw invalid();storage.requireAttachable(caller,task.getWorkspaceId(),task.getId(),i.resourceFileId);}
            case "LIBRARY_ASSET","LIBRARY_FOLDER" -> {String id=i.kind.equals("LIBRARY_ASSET")?i.libraryAssetId:i.libraryFolderId;if(id==null||storage.library(caller,task.getWorkspaceId(),i.kind,id)==null)throw invalid();}
            default -> throw invalid();
        }
    }
    /** Legacy writes replace URL items in only the named slots. FILE and stable library references survive. */
    @Transactional
    public void legacy(String caller,Task task,Map<String,String> changes) {
        for(var entry:changes.entrySet()) {
            if(entry.getValue()==null)continue;
            db.update("DELETE FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND slot=? AND kind='URL'",task.getId(),entry.getKey());
            if(!entry.getValue().isBlank()) {
                int count=db.queryForObject("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND slot=?",Integer.class,task.getId(),entry.getKey());
                if(count>=20)throw limit();
                int order=db.queryForObject("SELECT coalesce(max(\"sortOrder\"),-1)+1 FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND slot=?",Integer.class,task.getId(),entry.getKey());
                db.update("INSERT INTO \"TaskResourceItem\" (id,\"taskId\",\"workspaceId\",slot,kind,url,\"sortOrder\",\"createdById\") VALUES (?,?,?,?,'URL',?,?,?)",
                    UUID.randomUUID().toString(),task.getId(),task.getWorkspaceId(),entry.getKey(),entry.getValue(),order,caller);
            }
            tasks.enableProperties(task.getId(),new String[]{entry.getKey().equals("SCRIPT")?"REFERENCES":entry.getKey()});
        }
    }
    public static Map<String,String> legacyValues(String resources,String references,String collectFiles,String submission) {
        var result=new LinkedHashMap<String,String>();
        if(resources!=null){var p=TaskResourceFormat.parseResources(resources);result.put("RAW_FOOTAGE",p.linkRaw());result.put("BROLLS",p.linkBroll());result.put("SUBMISSION_FOLDER",p.submissionFolder());}
        if(references!=null){var p=TaskResourceFormat.parseReferences(references);result.put("REFERENCES",p.referenceLink());result.put("SCRIPT",p.scriptLink());}
        if(collectFiles!=null)result.put("COLLECT_FILES",collectFiles);
        if(submission!=null)result.put("SUBMISSION_FOLDER",submission);
        return result;
    }
    /** Compatibility fields are derived from authorized items, never from the retained legacy columns. */
    public void fill(xyz.hustlytasker.task.dto.response.TaskResponse response,String caller) {
        var current=guard.loadTaskForCaller(caller,response.getId(),WorkspaceRole.MEMBER).task();
        response.setPropertySet(xyz.hustlytasker.task.util.TaskProperties.effective(current));
        response.setPropertySetOrigin(current.getPropertySetOrigin());
        var items=visibleItems(caller,current);
        String raw=first(items,"RAW_FOOTAGE"),broll=first(items,"BROLLS"),sub=first(items,"SUBMISSION_FOLDER");
        String ref=first(items,"REFERENCES"),script=first(items,"SCRIPT");
        response.setResources(emptyToNull(TaskResourceFormat.packResources(new TaskResourceFormat.ResourceLinks(raw,broll,sub))));
        response.setReferences(emptyToNull(TaskResourceFormat.packReferences(new TaskResourceFormat.ReferenceLinks(ref,script))));
        response.setCollectFilesLink(first(items,"COLLECT_FILES")); response.setSubmissionFolder(sub);
        response.setResourceItems(items);
    }
    public void fill(xyz.hustlytasker.task.dto.response.TaskListItemResponse response,String caller) {
        // Not the endpoint's Start gate: a row the caller is gated for is never filled — its caller builds the locked row
        // (StartGate.lockedListItem) instead, and the marketplace pool (no assignee) is never gated.
        apply(response,visibleItems(caller,guard.loadTaskForCaller(caller,response.getId(),WorkspaceRole.MEMBER).task()));
    }
    /**
     * {@link #fill(xyz.hustlytasker.task.dto.response.TaskListItemResponse,String)} for a list's rows of one folder: every item in
     * one query, their files in one more, each library target once. A list has already decided which rows the caller may read and
     * leaves out the rows their Start gate closes, so nothing is authorized again here, row by row.
     */
    @Transactional(readOnly=true)
    public void fillAll(String caller,String workspaceId,List<xyz.hustlytasker.task.dto.response.TaskListItemResponse> responses) {
        if(responses.isEmpty())return;
        Object[] ids=responses.stream().map(xyz.hustlytasker.task.dto.response.TaskListItemResponse::getId).toArray();
        Map<String,List<Row>> byTask=new HashMap<>();
        db.query("SELECT * FROM \"TaskResourceItem\" WHERE \"workspaceId\"=? AND \"taskId\" = ANY(?) ORDER BY slot,\"sortOrder\",\"createdAt\",id",ps->{
            ps.setString(1,workspaceId);
            ps.setArray(2,ps.getConnection().createArrayOf("text",ids));
        },this::row).forEach(r->byTask.computeIfAbsent(r.taskId,k->new ArrayList<>()).add(r));
        var fileIds=byTask.values().stream().flatMap(List::stream).filter(r->r.kind.equals("FILE")).map(r->r.fileId).filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        var files=storage.fileInfos(workspaceId,fileIds);
        Map<String,Optional<ResourceFileLookup.LibraryInfo>> libraries=new HashMap<>();
        for(var response:responses) {
            apply(response,byTask.getOrDefault(response.getId(),List.of()).stream().map(r->item(r,r.fileId==null?null:files.get(r.fileId),!r.kind.startsWith("LIBRARY_")?null:
                libraries.computeIfAbsent(r.kind+":"+target(r),k->Optional.ofNullable(storage.library(caller,workspaceId,r.kind,target(r)))).orElse(null))).toList());
        }
    }
    private static void apply(xyz.hustlytasker.task.dto.response.TaskListItemResponse response,List<Item> items) {
        response.setResourceItems(items);
        response.setRawFootageUrl(first(items,"RAW_FOOTAGE"));
        var raw=items.stream().filter(i->i.slot.equals("RAW_FOOTAGE")).toList();
        response.setRawResourceCount(raw.size());
        response.setRawResourceLabel(raw.isEmpty()?null:raw.getFirst().available?raw.getFirst().label:"Unavailable");
    }
    private static String first(List<Item> items,String slot) {return items.stream().filter(i->i.slot.equals(slot)&&i.available&&i.url!=null).map(Item::url).findFirst().orElse(null);}
    private static String emptyToNull(String s){return s==null||s.isEmpty()?null:s;}
    private static String trim(String s){return s==null?null:s.trim();}
    private static AppException invalid(){return new AppException(ErrorCode.TASK_RESOURCE_INVALID);}
    private static AppException limit(){return new AppException(ErrorCode.TASK_RESOURCE_LIMIT);}
}
