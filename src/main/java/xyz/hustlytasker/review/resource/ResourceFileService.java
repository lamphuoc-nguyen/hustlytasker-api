package xyz.hustlytasker.review.resource;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import xyz.hustlytasker.task.resource.ResourceFileLookup;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.*;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.review.repository.*;
import xyz.hustlytasker.review.util.EditorFileScope;
import xyz.hustlytasker.common.exception.*;
import java.time.*;
import java.util.*;
import java.sql.*;

/** Immutable resource blobs: deliberately no ReviewAsset, media pipeline, notification, or status event. */
@Service
@RequiredArgsConstructor
public class ResourceFileService implements ResourceFileLookup {
    public static final long MAX_BYTES=2L*1024*1024*1024;
    public static final long PART_BYTES=8L*1024*1024;
    private static final Duration UPLOAD_TTL=Duration.ofHours(2), DOWNLOAD_TTL=Duration.ofMinutes(10);
    private final JdbcTemplate db;
    private final TaskAccessGuard taskGuard;
    private final WorkspaceAccessService access;
    private final EntitlementsService entitlements;
    private final QuotaService quota;
    private final R2Storage r2;
    private final ReviewAssetRepository assets;
    private final ReviewFolderRepository folders;
    private final EditorFileScope scope;
    private final Clock clock;
    // Start gate (V107): a task's resource file is its content — not downloadable by its assigned editor before Start.
    private final xyz.hustlytasker.task.util.StartGate startGate;

    public record Initiate(String workspaceId,String fileName,String contentType,long sizeBytes) {}
    public record Ticket(String id,String putUrl,List<R2Storage.PresignedPart> parts,long partSizeBytes,String contentType,String status,LocalDateTime expiresAt) {}
    public record Complete(List<R2Storage.UploadedPart> parts) {}
    private record FileRow(String id,String profile,String ws,String task,String name,String type,long size,String key,String staging,
                           String upload,String status,String uploader,String idempotency,LocalDateTime expires) {}
    private FileRow map(ResultSet r,int index) throws SQLException {return new FileRow(r.getString("id"),r.getString("profileId"),r.getString("workspaceId"),r.getString("taskId"),r.getString("fileName"),r.getString("contentType"),r.getLong("sizeBytes"),r.getString("r2Key"),r.getString("stagingKey"),r.getString("uploadId"),r.getString("status"),r.getString("uploadedById"),r.getString("idempotencyKey"),r.getTimestamp("expiresAt").toLocalDateTime());}
    private FileRow load(String id,boolean lock){return db.query("SELECT * FROM \"ResourceFile\" WHERE id=?"+(lock?" FOR UPDATE":""),this::map,id).stream().findFirst().orElseThrow(ResourceFileService::invalid);}
    private String write(String caller,String ws,String taskId) {
        access.verifyAccess(caller,ws,taskId==null?WorkspaceRole.ADMIN:WorkspaceRole.MEMBER);
        if(taskId!=null) {
            var ctx=taskGuard.loadTaskForCaller(caller,taskId,WorkspaceRole.MEMBER);
            if(!ws.equals(ctx.task().getWorkspaceId())||!ctx.isAdmin()&&!caller.equals(ctx.task().getAssigneeId()))throw invalid();
        }
        var workspace=taskGuard.loadActiveWorkspace(ws);entitlements.assertWriteAllowed(workspace.getProfileId());
        return workspace.getProfileId();
    }
    @Transactional
    public Ticket initiate(String caller,String taskId,Initiate request,String key) {
        if(request==null||request.workspaceId==null||request.fileName==null||request.fileName.isBlank()||request.fileName.length()>500||request.fileName.chars().anyMatch(Character::isISOControl)
            ||request.sizeBytes<=0||request.sizeBytes>MAX_BYTES||key==null||key.isBlank()||key.length()>160)throw invalid();
        String profile=write(caller,request.workspaceId,taskId);
        String type=request.contentType==null||request.contentType.isBlank()?"application/octet-stream":request.contentType.trim();
        if(type.length()>200||type.chars().anyMatch(Character::isISOControl))throw invalid();
        db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))","resource-file:"+caller+":"+key);
        var found=db.query("SELECT * FROM \"ResourceFile\" WHERE \"uploadedById\"=? AND \"idempotencyKey\"=? FOR UPDATE",this::map,caller,key);
        if(!found.isEmpty()) {
            var f=found.getFirst();
            if(!f.ws.equals(request.workspaceId)||!Objects.equals(f.task,taskId)||!f.name.equals(request.fileName.trim())||f.size!=request.sizeBytes||!f.type.equals(type))throw invalid();
            if(f.status.equals("FAILED"))throw new AppException(ErrorCode.TASK_RESOURCE_FILE_NOT_READY);
            if(f.status.equals("PENDING")) {
                if(f.expires.isBefore(LocalDateTime.now(clock)))quota.assertCanStore(profile,f.size);
                db.update("UPDATE \"ResourceFile\" SET \"expiresAt\"=? WHERE id=?",LocalDateTime.now(clock).plus(UPLOAD_TTL),f.id);
                f=load(f.id,false);
            }
            return ticket(f);
        }
        // Reserve pending bytes too. The quota's own storage lock (N82) serializes every upload of the agency's pool.
        quota.assertCanStore(profile,request.sizeBytes);
        String id=UUID.randomUUID().toString(),finalKey="task-resources/"+profile+"/"+id+"/blob",stage="task-resource-staging/"+profile+"/"+id;
        String upload=request.sizeBytes>100L*1024*1024?r2.createMultipartUpload(stage,type):R2Storage.SINGLE_PART_UPLOAD_ID;
        db.update("INSERT INTO \"ResourceFile\" (id,\"profileId\",\"workspaceId\",\"taskId\",\"r2Key\",\"stagingKey\",\"uploadId\",\"fileName\",\"contentType\",\"sizeBytes\",\"uploadedById\",\"idempotencyKey\",\"expiresAt\") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
            id,profile,request.workspaceId,taskId,finalKey,stage,upload,request.fileName.trim(),type,request.sizeBytes,caller,key,LocalDateTime.now(clock).plus(UPLOAD_TTL));
        return ticket(load(id,false));
    }
    private Ticket ticket(FileRow f) {
        if(f.status.equals("READY"))return new Ticket(f.id,null,List.of(),PART_BYTES,f.type,f.status,f.expires);
        return new Ticket(f.id,f.upload.equals(R2Storage.SINGLE_PART_UPLOAD_ID)?r2.presignPutObject(f.staging,f.type,UPLOAD_TTL):null,
            f.upload.equals(R2Storage.SINGLE_PART_UPLOAD_ID)?List.of():r2.presignUploadParts(f.staging,f.upload,parts(f.size),UPLOAD_TTL),PART_BYTES,f.type,f.status,f.expires);
    }
    @Transactional
    public FileInfo complete(String caller,String id,Complete request) {
        var f=load(id,true); if(!caller.equals(f.uploader))throw invalid();
        write(caller,f.ws,f.task); // Membership, assignment, plan and active workspace are rechecked after upload.
        if(f.status.equals("READY"))return info(f);
        if(!f.status.equals("PENDING"))throw new AppException(ErrorCode.TASK_RESOURCE_FILE_NOT_READY);
        if(!f.upload.equals(R2Storage.SINGLE_PART_UPLOAD_ID) && r2.headObject(f.staging).isEmpty()) {
            var completed=request==null?null:request.parts;
            if(completed==null||completed.size()!=parts(f.size))throw invalid();
            for(int i=0;i<completed.size();i++)if(completed.get(i).partNumber()!=i+1||completed.get(i).etag()==null||completed.get(i).etag().isBlank())throw invalid();
            r2.completeMultipartUpload(f.staging,f.upload,completed);
        }
        var stored=r2.headObject(f.staging).orElseThrow(()->new AppException(ErrorCode.TASK_RESOURCE_FILE_NOT_READY));
        if(stored.sizeBytes()!=f.size)throw invalid();
        long incoming=f.expires.isBefore(LocalDateTime.now(clock))?f.size:0;
        quota.checkCanStore(f.profile,incoming); // No lock yet: skip a copy that cannot fit anyway.
        // Tickets only ever write staging. Retrying an old PUT cannot overwrite a READY resource.
        r2.copyObject(f.staging,f.key);
        if(r2.headObject(f.key).map(R2Storage.StoredObject::sizeBytes).orElse(-1L)!=f.size)throw invalid();
        // N82: the agency's storage lock is taken only after the copy (up to 2 GB), so no other upload of the pool waits on it.
        try {quota.assertCanStore(f.profile,incoming);}
        catch(AppException e) {r2.deleteObject(f.key);throw e;}
        db.update("UPDATE \"ResourceFile\" SET status='READY',\"readyAt\"=? WHERE id=?",LocalDateTime.now(clock),id);
        return info(f);
    }
    @Override @Transactional(noRollbackFor=AppException.class)
    public FileInfo requireAttachable(String caller,String ws,String taskId,String fileId) {
        var f=load(fileId,true);
        if(!f.ws.equals(ws)||f.task!=null&&!f.task.equals(taskId))throw invalid();
        access.verifyAccess(caller,ws,WorkspaceRole.MEMBER);
        if(!caller.equals(f.uploader)&&!canReadReference(caller,f))throw invalid();
        if(!f.status.equals("READY"))throw new AppException(ErrorCode.TASK_RESOURCE_FILE_NOT_READY);
        return info(f);
    }
    @Override @Transactional(readOnly=true)
    public FileInfo fileInfo(String ws,String id) {
        return db.query("SELECT * FROM \"ResourceFile\" WHERE id=? AND \"workspaceId\"=? AND status='READY'",this::map,id,ws).stream().findFirst().map(ResourceFileService::info).orElse(null);
    }
    @Override @Transactional(readOnly=true)
    public java.util.Map<String,FileInfo> fileInfos(String ws,java.util.Collection<String> ids) {
        if(ids.isEmpty())return java.util.Map.of();
        var files=new java.util.HashMap<String,FileInfo>();
        db.query("SELECT * FROM \"ResourceFile\" WHERE \"workspaceId\"=? AND status='READY' AND id = ANY(?)",ps->{
            ps.setString(1,ws);
            ps.setArray(2,ps.getConnection().createArrayOf("text",ids.toArray()));
        },this::map).forEach(f->files.put(f.id,info(f)));
        return files;
    }
    @Transactional(readOnly=true)
    public String download(String caller,String id) {
        var f=load(id,false);
        if(!f.status.equals("READY")||!canReadReference(caller,f))throw invalid();
        return r2.presignGetObject(f.key,DOWNLOAD_TTL,f.name);
    }
    private boolean canReadReference(String caller,FileRow f) {
        var ids=db.queryForList("SELECT DISTINCT \"taskId\" FROM \"TaskResourceItem\" WHERE \"resourceFileId\"=? AND \"workspaceId\"=?",String.class,f.id,f.ws);
        boolean gated=false;
        for(String id:ids)try {
            var ctx=taskGuard.loadTaskForCaller(caller,id,WorkspaceRole.MEMBER);
            if(!startGate.isLocked(ctx,caller))return true;
            gated=true; // readable only through a task the caller has not started: the Start gate's answer, below
        }catch(AppException ignored){}
        if(gated)throw new AppException(xyz.hustlytasker.common.exception.ErrorCode.TASK_START_REQUIRED_TO_VIEW);
        return false;
    }
    @Override @Transactional(readOnly=true)
    public LibraryInfo library(String caller,String ws,String kind,String id) {
        access.verifyAccess(caller,ws,WorkspaceRole.MEMBER);
        if(id==null)return null;
        if(kind.equals("LIBRARY_ASSET"))return assets.findByIdAndDeletedAtIsNull(id).filter(a->ws.equals(a.getWorkspaceId())&&scope.canSee(caller,ws,a))
            .map(a->new LibraryInfo(a.getName(),"/dashboard/files?asset="+a.getId()+(a.getFolderId()==null?"":"&folder="+a.getFolderId()))).orElse(null);
        if(kind.equals("LIBRARY_FOLDER"))return folders.findById(id).filter(f->f.getDeletedAt()==null&&ws.equals(f.getWorkspaceId())&&scope.of(caller,ws).map(s->s.canOpen(f)).orElse(true))
            .map(f->new LibraryInfo(f.getName(),"/dashboard/files?folder="+f.getId())).orElse(null);
        return null;
    }
    private static int parts(long bytes){return (int)((bytes+PART_BYTES-1)/PART_BYTES);}
    private static FileInfo info(FileRow f){return new FileInfo(f.id,f.name,f.size,f.type);}
    private static AppException invalid(){return new AppException(ErrorCode.TASK_RESOURCE_INVALID);}
}
