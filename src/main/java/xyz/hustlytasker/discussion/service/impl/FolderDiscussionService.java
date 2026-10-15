package xyz.hustlytasker.discussion.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.type.TypeReference;
import xyz.hustlytasker.discussion.dto.DiscussionDtos;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.service.ProjectFolderService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.*;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.*;
import xyz.hustlytasker.common.exception.*;
import java.time.*;
import java.sql.Timestamp;
import java.util.*;

/** Q4: a workspace folder's team thread. No project-thread fallback and no client/portal audience. */
@Service
@RequiredArgsConstructor
public class FolderDiscussionService {
    private final ProjectFolderService folders;
    private final TaskRepository tasks;
    private final ClientRepository projects;
    private final UserRepository users;
    private final WorkspaceRepository workspaces;
    private final WorkspaceMemberRepository members;
    private final ProfileQuotaPort quota;
    private final NotificationActionsService notifications;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Clock clock;
    private static final LocalDateTime EPOCH=LocalDateTime.of(1970,1,1,0,0);

    private ProjectFolder readable(String caller,String ws,String id) {
        var f=folders.requireReadable(caller,ws,id);
        if(!folders.canReadTeamContent(caller,ws,id)) throw new AppException(ErrorCode.PROJECT_FOLDER_NOT_FOUND);
        if(!"INDEPENDENT".equals(f.getResourceMode())) throw new AppException(ErrorCode.PROJECT_FOLDER_NOT_ACTIVATED);
        return f;
    }
    private String writable(String caller,String ws,String id) {
        folders.lockForContent(caller,ws,id); readable(caller,ws,id);
        String profile=workspaces.findById(ws).orElseThrow().getProfileId(); quota.assertWriteAllowed(profile); return profile;
    }
    @Transactional(readOnly=true)
    public DiscussionDtos.Thread thread(String caller,String ws,String id,LocalDateTime before,LocalDateTime after) {
        var f=readable(caller,ws,id);
        int limit=after==null?40:100;
        String filter=after!=null?" AND m.\"createdAt\">=?":before!=null?" AND m.\"createdAt\"<?":"";
        List<Object> args=new ArrayList<>(List.of(ws,id)); if(after!=null) args.add(after); else if(before!=null) args.add(before); args.add(limit+1);
        var rows=jdbc.queryForList("SELECT m.* FROM \"ProjectFolderMessage\" m WHERE m.\"workspaceId\"=? AND m.\"projectFolderId\"=? AND m.\"deletedAt\" IS NULL"+filter+" ORDER BY m.\"createdAt\" "+(after!=null?"ASC":"DESC")+",m.id LIMIT ?",args.toArray());
        boolean more=rows.size()>limit;
        var page=new ArrayList<>(rows.subList(0,Math.min(limit,rows.size()))); if(after==null) Collections.reverse(page);
        var messages=page.stream().map(row->message(caller,f,row)).toList();
        long unread=unreadCount(caller,ws,id);
        var channel=new DiscussionDtos.Channel("folder:"+ws+":"+id,DiscussionDtos.ChannelKind.PROJECT,f.getName(),false,
                messages.isEmpty()?null:messages.getLast().createdAt(),null,unread);
        return new DiscussionDtos.Thread(f.getClientId(),f.getName(),channel,messages,more,lastRead(caller,id),unread);
    }
    @Transactional
    public DiscussionDtos.Message post(String caller,String ws,String id,DiscussionDtos.PostMessageRequest request) {
        String profile=writable(caller,ws,id); var f=readable(caller,ws,id);
        String body=request.body()==null?"":request.body().strip();
        if(body.isBlank() || body.length()>4000) throw new AppException(ErrorCode.DISCUSSION_BODY_REQUIRED);
        List<String> mentions=distinct(request.mentionIds()).stream().filter(u->!u.equals(caller)).filter(u->canRead(u,ws,id)).toList();
        List<String> refs=distinct(request.taskIds()); List<Integer> projectIds=distinct(request.projectIds());
        if(mentions.size()>20 || refs.size()>10 || projectIds.size()>10) throw new AppException(ErrorCode.DISCUSSION_BAD_REFERENCE);
        for(String ref:refs) if(!taskRef(caller,f,ref).available()) throw new AppException(ErrorCode.DISCUSSION_BAD_REFERENCE);
        if(projectIds.stream().anyMatch(p->!p.equals(f.getClientId()))) throw new AppException(ErrorCode.DISCUSSION_BAD_REFERENCE);
        String messageId=UUID.randomUUID().toString(); LocalDateTime now=LocalDateTime.now(clock);
        jdbc.update("INSERT INTO \"ProjectFolderMessage\" (id,\"projectFolderId\",\"workspaceId\",\"authorId\",body,\"createdAt\",\"mentionIds\",\"taskIds\",\"projectIds\") VALUES (?,?,?,?,?,?,?::jsonb,?::jsonb,?::jsonb)",
                messageId,id,ws,caller,body,now,mapper.writeValueAsString(mentions),mapper.writeValueAsString(refs),mapper.writeValueAsString(projectIds));
        markRead(caller,ws,id);
        if(!mentions.isEmpty()) notifications.createBulkInternal(mentions,new CreateNotificationParams(null,NotificationType.DISCUSSION_MENTION,
                person(caller).name()+" mentioned you in "+f.getName(),body.substring(0,Math.min(160,body.length())),caller,null,
                mapper.writeValueAsString(Map.of("profileId",profile,"workspaceId",ws,"projectId",f.getClientId(),"projectFolderId",id,"messageId",messageId,
                        "url","/dashboard/projects/"+f.getClientId()+"?folder="+id+"&discuss=1"))));
        return message(caller,f,jdbc.queryForMap("SELECT * FROM \"ProjectFolderMessage\" WHERE id=?",messageId));
    }
    @Transactional
    public void delete(String caller,String ws,String id,String messageId) {
        writable(caller,ws,id);
        var rows=jdbc.queryForList("SELECT \"authorId\" FROM \"ProjectFolderMessage\" WHERE id=? AND \"workspaceId\"=? AND \"projectFolderId\"=? AND \"deletedAt\" IS NULL FOR UPDATE",messageId,ws,id);
        if(rows.isEmpty()) throw new AppException(ErrorCode.DISCUSSION_MESSAGE_NOT_FOUND);
        if(!caller.equals(rows.getFirst().get("authorId"))) throw new AppException(ErrorCode.DISCUSSION_NOT_AUTHOR);
        jdbc.update("UPDATE \"ProjectFolderMessage\" SET \"deletedAt\"=CURRENT_TIMESTAMP WHERE id=?",messageId);
    }
    @Transactional
    public void markRead(String caller,String ws,String id) {
        readable(caller,ws,id);
        jdbc.update("INSERT INTO \"ProjectFolderDiscussionRead\" (\"projectFolderId\",\"userId\",\"lastReadAt\") VALUES (?,?,?) ON CONFLICT (\"projectFolderId\",\"userId\") DO UPDATE SET \"lastReadAt\"=greatest(\"ProjectFolderDiscussionRead\".\"lastReadAt\",excluded.\"lastReadAt\")",id,caller,LocalDateTime.now(clock));
    }
    @Transactional(readOnly=true)
    public DiscussionDtos.Unread unread(String caller,String ws,String id) {readable(caller,ws,id); return new DiscussionDtos.Unread(unreadCount(caller,ws,id));}
    private long unreadCount(String caller,String ws,String id) {
        return jdbc.queryForObject("SELECT count(*) FROM \"ProjectFolderMessage\" WHERE \"workspaceId\"=? AND \"projectFolderId\"=? AND \"authorId\"<>? AND \"deletedAt\" IS NULL AND \"createdAt\">?",Long.class,ws,id,caller,lastRead(caller,id));
    }
    private LocalDateTime lastRead(String caller,String id) {
        var times=jdbc.queryForList("SELECT \"lastReadAt\" FROM \"ProjectFolderDiscussionRead\" WHERE \"projectFolderId\"=? AND \"userId\"=?",Timestamp.class,id,caller);
        return times.isEmpty()?EPOCH:times.getFirst().toLocalDateTime();
    }
    private boolean canRead(String caller,String ws,String id) {try {readable(caller,ws,id); return true;} catch(AppException denied) {return false;}}
    private DiscussionDtos.Person person(String id) {
        return users.findById(id).map(u->new DiscussionDtos.Person(id,u.getDisplayName()!=null&&!u.getDisplayName().isBlank()?u.getDisplayName():u.getUsername(),u.getAvatarUrl()))
                .orElse(new DiscussionDtos.Person(id,"Former teammate",null));
    }
    private DiscussionDtos.TaskRef taskRef(String caller,ProjectFolder f,String id) {
        var task=tasks.findById(id).orElse(null);
        boolean admin=members.findByUserIdAndWorkspaceId(caller,f.getWorkspaceId()).map(m->m.getRole().isAtLeast(WorkspaceRole.ADMIN)).orElse(false);
        boolean visible=task!=null && f.getWorkspaceId().equals(task.getWorkspaceId()) && f.getId().equals(task.getProjectFolderId())
                && (admin || caller.equals(task.getAssigneeId()));
        return visible?new DiscussionDtos.TaskRef(id,task.getTitle(),task.getStatus(),true):new DiscussionDtos.TaskRef(id,null,null,false);
    }
    private DiscussionDtos.Message message(String caller,ProjectFolder f,Map<String,Object> row) {
        var mentioned=mapper.readValue(row.get("mentionIds").toString(),new TypeReference<List<String>>(){});
        var refs=mapper.readValue(row.get("taskIds").toString(),new TypeReference<List<String>>(){});
        var projectIds=mapper.readValue(row.get("projectIds").toString(),new TypeReference<List<Integer>>(){});
        var project=projects.findById(f.getClientId()).orElse(null);
        return new DiscussionDtos.Message((String)row.get("id"),person((String)row.get("authorId")),null,(String)row.get("body"),((Timestamp)row.get("createdAt")).toLocalDateTime(),caller.equals(row.get("authorId")),
                mentioned.stream().map(this::person).toList(),refs.stream().map(id->taskRef(caller,f,id)).toList(),
                projectIds.stream().map(id->new DiscussionDtos.ProjectRef(id,project==null?null:project.getName(),project!=null && id.equals(f.getClientId()))).toList());
    }
    private static <T> List<T> distinct(List<T> values) {return values==null?List.of():values.stream().filter(Objects::nonNull).distinct().toList();}
}
