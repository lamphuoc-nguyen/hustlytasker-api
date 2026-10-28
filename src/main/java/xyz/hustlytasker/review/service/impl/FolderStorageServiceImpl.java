package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;
import xyz.hustlytasker.review.foldercopy.FolderStorageService;
import xyz.hustlytasker.review.entity.*;
import xyz.hustlytasker.review.repository.*;
import xyz.hustlytasker.review.util.*;
import xyz.hustlytasker.review.dto.request.*;
import xyz.hustlytasker.review.service.ReviewTrashService;
import xyz.hustlytasker.task.service.ProjectFolderService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class FolderStorageServiceImpl implements FolderStorageService {
    private final ProjectFolderService projectFolders;
    private final TaskRepository tasks;
    private final ClientRepository clients;
    private final ReviewFolderRepository folders;
    private final ReviewAssetRepository assets;
    private final ReviewVersionRepository versions;
    private final ReviewFolderPathResolver paths;
    private final ReviewAccessGuard access;
    private final EditorFileScope editorScope;
    private final EntitlementsService entitlements;
    private final QuotaService quota;
    private final ReviewTrashService trash;
    private final JdbcTemplate jdbc;
    private final EntityManager entities;
    private final Clock clock;

    @Override
    @Transactional
    public String ensureRoot(String caller,String ws,String folderId,boolean preparingCopy) {
        var workspace=access.requireActiveWorkspaceAccess(caller,ws,WorkspaceRole.MEMBER);
        var folder=projectFolders.lockForContent(caller,ws,folderId);
        if(preparingCopy) editorScope.requireWriter(caller,ws);
        else if(!"INDEPENDENT".equals(folder.getResourceMode())) throw new AppException(ErrorCode.PROJECT_FOLDER_NOT_ACTIVATED);
        if(!editorScope.isAdmin(caller,ws) && !tasks.findAssignedProjectFolderIds(ws,caller).contains(folderId)) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        String present=existingRoot(ws,folderId);
        if(present!=null) return present;
        entitlements.assertWriteAllowed(workspace.getProfileId());
        folders.acquireAdvisoryLock("review:tree:"+ws);
        present=existingRoot(ws,folderId);
        if(present!=null) return present;
        var project=clients.findByIdAndProfileId(folder.getClientId(),workspace.getProfileId())
                .orElseThrow(()->new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        var root=paths.ensureRootFolder(ws,caller);
        var parent=paths.ensureProjectFolder(root,folder.getClientId().toString(),project.getName(),caller);
        Set<String> taken=new HashSet<>(jdbc.queryForList("SELECT lower(name) FROM \"ReviewFolder\" WHERE \"workspaceId\"=? AND \"parentId\"=? AND \"deletedAt\" IS NULL",String.class,ws,parent.getId()));
        String name=uniqueName(folder.getName(),taken);
        return folders.saveAndFlush(ReviewFolder.builder().workspaceId(ws).parentId(parent.getId()).projectFolderId(folderId)
                .name(name).path(parent.getPath()+"/"+name).depth(parent.getDepth()+1).createdById(caller).build()).getId();
    }

    @Override
    @Transactional(readOnly=true)
    public String existingRoot(String ws,String folderId) {
        return jdbc.queryForList("SELECT id FROM \"ReviewFolder\" WHERE \"workspaceId\"=? AND \"projectFolderId\"=? AND \"deletedAt\" IS NULL",String.class,ws,folderId).stream().findFirst().orElse(null);
    }

    @Override
    @Transactional(readOnly=true)
    public List<Asset> parentAssets(String caller,String ws,Integer clientId) {
        var workspace=access.requireActiveWorkspaceAccess(caller,ws,WorkspaceRole.MEMBER);
        editorScope.requireWriter(caller,ws);
        clients.findByIdAndProfileId(clientId,workspace.getProfileId()).orElseThrow(()->new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        Set<String> parentTree=parentTree(ws,clientId);
        if(parentTree.isEmpty()) return List.of();
        return assets.findByWorkspaceIdAndFolderIdInAndDeletedAtIsNull(ws,parentTree).stream().filter(a->a.getTaskId()==null)
                .sorted(Comparator.comparing(ReviewAsset::getName).thenComparing(ReviewAsset::getId)).map(a->{
                    var history=history(ws,a.getId());
                    var head=history.stream().filter(v->v.getId().equals(a.getCurrentVersionId())).findFirst().orElse(null);
                    return new Asset(a.getId(),a.getName(),a.getMediaKind().name(),history.size(),history.stream().mapToLong(v->bytes(v.getSizeBytes())).sum(),fingerprint(ws,a.getId()),ready(head),ready(head) && history.stream().allMatch(FolderStorageServiceImpl::ready));
                }).toList();
    }

    private Set<String> parentTree(String ws,Integer clientId) {
        var all=folders.findByWorkspaceIdAndDeletedAtIsNullOrderByNameAsc(ws,Limit.of(5001));
        if(all.size()>5000) throw new AppException(ErrorCode.REVIEW_TREE_TOO_LARGE);
        Set<String> blocked=new HashSet<>();
        all.stream().filter(f->f.getProjectFolderId()!=null).forEach(f->blocked.add(f.getId()));
        boolean expanded;
        do { expanded=false; for(var f:all) if(blocked.contains(f.getParentId()) && blocked.add(f.getId())) expanded=true; } while(expanded);
        Set<String> selected=new HashSet<>();
        all.stream().filter(f->!blocked.contains(f.getId()) && clientId.toString().equals(f.getClientId())).forEach(f->selected.add(f.getId()));
        boolean grew;
        do { grew=false; for(var f:all) if(!blocked.contains(f.getId()) && selected.contains(f.getParentId()) && selected.add(f.getId())) grew=true; } while(grew);
        return selected;
    }

    @Override
    @Transactional
    public List<Copied> copyAssets(String caller,String ws,String folderId,List<String> ids,boolean allVersions,Map<String,String> expectedHashes) {
        var workspace=access.requireActiveWorkspaceAccess(caller,ws,WorkspaceRole.MEMBER);
        editorScope.requireWriter(caller,ws); entitlements.assertWriteAllowed(workspace.getProfileId());
        var folder=projectFolders.lockForContent(caller,ws,folderId);
        if(ids.isEmpty()) return List.of();
        if(ids.size()>200 || new HashSet<>(ids).size()!=ids.size()) throw new AppException(ErrorCode.REVIEW_COPY_TOO_LARGE);
        folders.acquireAdvisoryLock("review:tree:"+ws);
        Set<String> sourceFolders=parentTree(ws,folder.getClientId());
        // Asset locks also serialize changes to the head. Refresh after obtaining them: a cached source can be stale.
        for(String id:ids.stream().sorted().toList()) {
            if(jdbc.queryForList("SELECT id FROM \"ReviewAsset\" WHERE id=? AND \"workspaceId\"=? AND \"deletedAt\" IS NULL FOR UPDATE",String.class,id,ws).isEmpty()) throw missing();
        }
        var sources=assets.findByWorkspaceIdAndIdIn(ws,ids);
        List<Copied> result=new ArrayList<>();
        Map<String,List<ReviewVersion>> selections=new LinkedHashMap<>();
        for(var source:sources) {
            entities.refresh(source);
            if(source.getTaskId()!=null || !sourceFolders.contains(source.getFolderId()) || source.getDeletedAt()!=null) throw missing();
            if(expectedHashes==null || !Objects.equals(expectedHashes.get(source.getId()),fingerprint(ws,source.getId()))) throw new AppException(ErrorCode.FOLDER_COPY_SOURCE_CHANGED);
            var history=history(ws,source.getId());
            var selected=allVersions?history:history.stream().filter(v->v.getId().equals(source.getCurrentVersionId())).toList();
            if(selected.isEmpty() || selected.stream().anyMatch(v->!ready(v)) || history.stream().noneMatch(v->v.getId().equals(source.getCurrentVersionId()) && ready(v))) {
                result.add(new Copied(source.getId(),null,"SKIPPED_NOT_READY",null)); continue;
            }
            selections.put(source.getId(),selected);
        }
        long size=selections.values().stream().flatMap(Collection::stream).mapToLong(v->bytes(v.getSizeBytes())).sum();
        quota.assertCanStore(workspace.getProfileId(),size);
        String target=ensureRoot(caller,ws,folderId,true);
        Set<String> taken=new HashSet<>(assets.findLiveLowerNamesInFolder(ws,target));
        long headBytes=0; int count=0;
        for(var source:sources) {
            var selected=selections.get(source.getId()); if(selected==null) continue;
            String name=uniqueName(source.getName(),taken); taken.add(name.toLowerCase(Locale.ROOT));
            var copy=assets.saveAndFlush(ReviewAsset.builder().workspaceId(ws).folderId(target).name(name).mediaKind(source.getMediaKind()).createdById(caller).build());
            String headId=null; int number=1;
            for(var original:selected) {
                var copied=versions.saveAndFlush(cloneVersion(original,copy.getId(),number++));
                if(original.getId().equals(source.getCurrentVersionId())) { headId=copied.getId(); headBytes+=bytes(copied.getSizeBytes()); }
            }
            assets.setCurrentVersion(copy.getId(),headId);
            result.add(new Copied(source.getId(),copy.getId(),"COPIED",fingerprint(ws,copy.getId()))); count++;
        }
        if(count>0) folders.addToCounters(target,count,headBytes);
        return result;
    }

    private ReviewVersion cloneVersion(ReviewVersion v,String assetId,int number) {
        return ReviewVersion.builder().workspaceId(v.getWorkspaceId()).assetId(assetId).versionNumber(number)
                .fileName(v.getFileName()).mediaKind(v.getMediaKind()).mimeType(v.getMimeType()).sizeBytes(v.getSizeBytes())
                .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploadedAt(v.getUploadedAt()).readyAt(LocalDateTime.now(clock)).durationMs(v.getDurationMs())
                .fpsNumerator(v.getFpsNumerator()).fpsDenominator(v.getFpsDenominator()).width(v.getWidth()).height(v.getHeight())
                .videoCodec(v.getVideoCodec()).audioCodec(v.getAudioCodec()).r2Key(v.getR2Key()).thumbnailKey(v.getThumbnailKey())
                .previewKey(v.getPreviewKey()).previewFailedAt(v.getPreviewFailedAt()).thumbTime(v.getThumbTime())
                .muxPlaybackId(v.getMuxPlaybackId()).muxAssetId(null).uploaderId(v.getUploaderId()).build();
    }

    @Override
    @Transactional
    public boolean revertAsset(String caller,String ws,String folderId,String assetId,String copiedHash) {
        access.requireActiveWorkspaceAccess(caller,ws,WorkspaceRole.MEMBER); editorScope.requireWriter(caller,ws);
        projectFolders.lockForContent(caller,ws,folderId); folders.acquireAdvisoryLock("review:tree:"+ws);
        if(jdbc.queryForList("SELECT id FROM \"ReviewAsset\" WHERE id=? AND \"workspaceId\"=? FOR UPDATE",String.class,assetId,ws).isEmpty()) return false;
        var asset=assets.findByIdAndDeletedAtIsNull(assetId).filter(a->ws.equals(a.getWorkspaceId())).orElse(null);
        if(asset==null || !Objects.equals(asset.getFolderId(),existingRoot(ws,folderId)) || !Objects.equals(copiedHash,fingerprint(ws,assetId))) return false;
        trash.deleteItems(caller,DeleteReviewItemsRequest.builder().workspaceId(ws).items(List.of(ReviewTrashItemRef.builder().type(ReviewTrashItemType.ASSET).id(assetId).build())).build());
        return true;
    }

    private List<ReviewVersion> history(String ws,String id) {
        return versions.findByWorkspaceIdAndAssetIdOrderByVersionNumberAsc(ws,id).stream().filter(v->v.getDeletedAt()==null).toList();
    }
    private String fingerprint(String ws,String id) {
        return jdbc.queryForObject("""
                SELECT md5(to_jsonb(a)::text ||
                  coalesce((SELECT string_agg(to_jsonb(v)::text, E'\\n' ORDER BY v."versionNumber")
                    FROM "ReviewVersion" v WHERE v."assetId"=a.id),'') ||
                  coalesce((SELECT string_agg(to_jsonb(c)::text, E'\\n' ORDER BY c.id)
                    FROM "ReviewComment" c JOIN "ReviewVersion" v ON v.id=c."versionId" WHERE v."assetId"=a.id),'') ||
                  coalesce((SELECT string_agg(to_jsonb(s)::text, E'\\n' ORDER BY s.id)
                    FROM "ShareLinkItem" s WHERE s."assetId"=a.id),''))
                FROM "ReviewAsset" a WHERE a.id=? AND a."workspaceId"=?
                """,String.class,id,ws);
    }
    private static boolean ready(ReviewVersion v) { return v!=null && v.getDeletedAt()==null && v.getPipelineStatus()==ReviewPipelineStatus.READY && v.getR2Key()!=null; }
    private static long bytes(Long value) { return value==null?0:value; }
    private static AppException missing() { return new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND); }
    private static String uniqueName(String original,Set<String> taken) {
        String name=original.length()>240?original.substring(0,240):original;
        if(!taken.contains(name.toLowerCase(Locale.ROOT))) return name;
        int dot=name.lastIndexOf('.'); String stem=dot>0?name.substring(0,dot):name,ext=dot>0?name.substring(dot):"";
        for(int i=2;i<1000;i++) { String candidate=stem+" ("+i+")"+ext; if(!taken.contains(candidate.toLowerCase(Locale.ROOT))) return candidate; }
        throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
    }
}
