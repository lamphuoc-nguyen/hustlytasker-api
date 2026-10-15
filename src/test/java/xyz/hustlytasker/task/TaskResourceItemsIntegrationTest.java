package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import xyz.hustlytasker.crm.service.impl.*;
import xyz.hustlytasker.crm.dto.request.*;
import xyz.hustlytasker.crm.entity.*;
import xyz.hustlytasker.crm.repository.*;
import xyz.hustlytasker.task.entity.*;
import xyz.hustlytasker.task.repository.*;
import xyz.hustlytasker.task.service.ProjectFolderService;
import xyz.hustlytasker.tenant.entity.*;
import xyz.hustlytasker.tenant.repository.*;
import xyz.hustlytasker.client.entity.*;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.user.entity.*;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.common.exception.*;
import xyz.hustlytasker.review.entity.*;
import xyz.hustlytasker.review.repository.*;
import xyz.hustlytasker.review.foldercopy.FolderStorageService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** D2: property metadata does not change values, lifecycle, or update authorization. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskResourceItemsIntegrationTest {
    @Container static PostgreSQLContainer<?> postgres=new PostgreSQLContainer<>("postgres:18-alpine");
    @Container static GenericContainer<?> redis=new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",postgres::getJdbcUrl); r.add("spring.datasource.username",postgres::getUsername);
        r.add("spring.datasource.password",postgres::getPassword); r.add("spring.data.redis.host",redis::getHost);
        r.add("spring.data.redis.port",()->redis.getMappedPort(6379)); r.add("app.review.mock",()->"true");
    }
    @MockitoBean JavaMailSender mail;
    @Autowired JdbcTemplate db;
    @Autowired UserRepository users;
    @Autowired ProfileRepository profiles;
    @Autowired ProfileAccessRepository profileAccess;
    @Autowired WorkspaceRepository workspaces;
    @Autowired WorkspaceMemberRepository members;
    @Autowired ClientRepository clients;
    @Autowired ProjectFolderRepository folderRows;
    @Autowired TaskRepository tasks;
    @Autowired ClientContactRepository contactRows;
    @Autowired ReviewFolderRepository storageFolders;
    @Autowired ReviewAssetRepository assets;
    @Autowired ReviewVersionRepository versions;
    @Autowired FolderCopyService copies;
    @Autowired ProjectFolderResourceService resources;
    @Autowired ClientContactServiceImpl contacts;
    @Autowired ProjectFolderService folders;
    @Autowired FolderStorageService storage;
    @Autowired TaskBrandScope brands;
    @Autowired xyz.hustlytasker.discussion.service.impl.FolderDiscussionService discussion;
    @Autowired xyz.hustlytasker.review.util.EditorFileScope fileScope;

    @Autowired xyz.hustlytasker.task.service.TaskService taskService;
    @Autowired xyz.hustlytasker.task.service.impl.TaskPropertyService propertyService;
    @Autowired TaskColumnRepository columns;
    @Autowired xyz.hustlytasker.task.service.TaskColumnService columnService;
    @Autowired xyz.hustlytasker.task.resource.TaskResourceService resourceService;
    @Autowired xyz.hustlytasker.review.resource.ResourceFileService resourceFiles;
    @Autowired xyz.hustlytasker.review.storage.R2Storage r2;
    @Autowired xyz.hustlytasker.review.billing.ResourceFileStorageUsageAdapter usage;
    @Autowired xyz.hustlytasker.review.resource.ResourceFileJanitor janitor;
    record F(String owner,String editor,String ws,String profile,Integer project,String folder) {}
    private User user(String tag) {String name=tag+UUID.randomUUID(); return users.save(User.builder().username(name).email(name+"@example.com").role(UserRole.USER).sessionVersion(0).emailVerified(true).build());}
    private F fixture(boolean pending) {
        User owner=user("fo"),editor=user("fe");
        var profile=profiles.save(Profile.builder().name("Folder test").build());
        var ws=workspaces.save(Workspace.builder().name("Workspace").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        members.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        members.save(WorkspaceMember.builder().userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        profileAccess.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        var project=clients.save(Client.builder().name("DentalSale").profileId(profile.getId()).status("ACTIVE").tier(ClientTier.standard).inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
        var folder=folderRows.save(ProjectFolder.builder().workspaceId(ws.getId()).clientId(project.getId()).name("October videos").resourceMode(pending?"PENDING":"INDEPENDENT").build());
        db.update("INSERT INTO \"ProjectWorkspaceBrief\" (\"workspaceId\",\"clientId\",\"profileId\",content) VALUES (?,?,?,?)",ws.getId(),project.getId(),profile.getId(),"Parent brief");
        return new F(owner.getId(),editor.getId(),ws.getId(),profile.getId(),project.getId(),folder.getId());
    }
    private xyz.hustlytasker.task.dto.response.TaskResponse create(F f) {
        return taskService.createTask(f.owner,f.ws,xyz.hustlytasker.task.dto.request.CreateTaskRequest.builder().title("Resources").clientId(f.project).propertySet("MINIMAL").build());
    }
    private xyz.hustlytasker.task.resource.TaskResourceService.Input url(String slot,String url) {return new xyz.hustlytasker.task.resource.TaskResourceService.Input(slot,"URL",url,null,null,null,null);}
    private xyz.hustlytasker.task.resource.TaskResourceService.Input file(String id) {return new xyz.hustlytasker.task.resource.TaskResourceService.Input("RAW_FOOTAGE","FILE",null,id,null,null,null);}
    private xyz.hustlytasker.review.resource.ResourceFileService.Ticket ready(F f,String key) {
        var ticket=resourceFiles.initiate(f.owner,null,new xyz.hustlytasker.review.resource.ResourceFileService.Initiate(f.ws,"brief.pdf","application/pdf",4),key);
        String stage=db.queryForObject("SELECT \"stagingKey\" FROM \"ResourceFile\" WHERE id=?",String.class,ticket.id());
        ((xyz.hustlytasker.review.storage.FakeR2Storage)r2).putForTest(stage,"test","application/pdf");
        resourceFiles.complete(f.owner,ticket.id(),null);return ticket;
    }
    @Test void oneUploadCanBeSharedAndRemovingAnItemDoesNotDeleteAnotherTasksFile() {
        var f=fixture(false);var a=create(f);var b=create(f);var ticket=ready(f,"shared");
        var first=resourceService.add(f.owner,a.getId(),file(ticket.id()));resourceService.add(f.owner,b.getId(),file(ticket.id()));
        assertEquals(4,usage.liveBytes(List.of(f.profile)));
        resourceService.delete(f.owner,a.getId(),first.id());
        assertTrue(resourceService.list(f.owner,a.getId()).isEmpty());assertEquals(1,resourceService.list(f.owner,b.getId()).size());
        assertNotNull(resourceFiles.download(f.owner,ticket.id()));
        assertTrue(taskService.getTask(f.owner,a.getId()).getPropertySet().contains("RAW_FOOTAGE"));
        assertEquals(a.getStatus(),taskService.getTask(f.owner,a.getId()).getStatus());
    }
    @Test void legacyRawWriteKeepsFileAndDoesNotFlattenOtherSlots() {
        var f=fixture(false);var task=create(f);var ticket=ready(f,"legacy");resourceService.add(f.owner,task.getId(),file(ticket.id()));
        resourceService.add(f.owner,task.getId(),url("RAW_FOOTAGE","https://example.com/old1"));resourceService.add(f.owner,task.getId(),url("RAW_FOOTAGE","https://example.com/old2"));
        resourceService.add(f.owner,task.getId(),url("BROLLS","https://example.com/b1"));resourceService.add(f.owner,task.getId(),url("BROLLS","https://example.com/b2"));
        var current=taskService.getTask(f.owner,task.getId());
        var result=taskService.updateTask(f.owner,task.getId(),xyz.hustlytasker.task.dto.request.UpdateTaskRequest.builder()
            .links(xyz.hustlytasker.task.dto.request.BulkTaskLinks.builder().linkRaw("https://example.com/new").build()).version(current.getVersion()).build());
        var items=resourceService.list(f.owner,task.getId());
        assertEquals(1,items.stream().filter(i->i.kind().equals("FILE")).count());assertEquals(2,items.stream().filter(i->i.slot().equals("BROLLS")).count());
        assertEquals(1,items.stream().filter(i->i.slot().equals("RAW_FOOTAGE")&&i.kind().equals("URL")).count());
        assertTrue(result.getResources().contains("https://example.com/new"));
    }
    @Test void uploadIsIdempotentAndReadyBlobCannotBeOverwrittenUsingTheOldTicket() {
        var f=fixture(false);var task=create(f);long assetsBefore=assets.count(),versionsBefore=versions.count();
        var first=ready(f,"immutable");var again=resourceFiles.initiate(f.owner,null,new xyz.hustlytasker.review.resource.ResourceFileService.Initiate(f.ws,"brief.pdf","application/pdf",4),"immutable");
        assertEquals(first.id(),again.id());assertEquals("READY",again.status());assertNull(again.putUrl());
        String stage=db.queryForObject("SELECT \"stagingKey\" FROM \"ResourceFile\" WHERE id=?",String.class,first.id());
        String key=db.queryForObject("SELECT \"r2Key\" FROM \"ResourceFile\" WHERE id=?",String.class,first.id());
        ((xyz.hustlytasker.review.storage.FakeR2Storage)r2).putForTest(stage,"evil","application/pdf");resourceFiles.complete(f.owner,first.id(),null);
        assertEquals("test",new String(r2.readHead(key,4),java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(assetsBefore,assets.count());assertEquals(versionsBefore,versions.count());assertEquals(task.getStatus(),taskService.getTask(f.owner,task.getId()).getStatus());
        assertThrows(AppException.class,()->resourceFiles.initiate(f.owner,null,new xyz.hustlytasker.review.resource.ResourceFileService.Initiate(f.ws,"other.pdf","application/pdf",4),"immutable"));
    }
    @Test void crossWorkspaceFilesAndUnreadyFilesAreRejectedWithoutAddingAnItem() {
        var f=fixture(false);var other=fixture(false);var task=create(f);var foreign=ready(other,"foreign");
        assertThrows(AppException.class,()->resourceService.add(f.owner,task.getId(),file(foreign.id())));
        var pending=resourceFiles.initiate(f.owner,null,new xyz.hustlytasker.review.resource.ResourceFileService.Initiate(f.ws,"pending.txt","text/plain",3),"pending");
        assertEquals(ErrorCode.TASK_RESOURCE_FILE_NOT_READY,assertThrows(AppException.class,()->resourceService.add(f.owner,task.getId(),file(pending.id()))).getErrorCode());
        assertTrue(resourceService.list(f.owner,task.getId()).isEmpty());
        assertThrows(AppException.class,()->resourceFiles.download(f.owner,foreign.id()));
    }
    @Test void completionRechecksAssignmentAfterAnEditorUploaded() {
        var f=fixture(false);var task=create(f);db.update("UPDATE \"Task\" SET \"assigneeId\"=? WHERE id=?",f.editor,task.getId());
        var ticket=resourceFiles.initiate(f.editor,task.getId(),new xyz.hustlytasker.review.resource.ResourceFileService.Initiate(f.ws,"notes.txt","text/plain",4),"revoked");
        String stage=db.queryForObject("SELECT \"stagingKey\" FROM \"ResourceFile\" WHERE id=?",String.class,ticket.id());
        ((xyz.hustlytasker.review.storage.FakeR2Storage)r2).putForTest(stage,"test","text/plain");
        db.update("UPDATE \"Task\" SET \"assigneeId\"=NULL WHERE id=?",task.getId());
        assertThrows(AppException.class,()->resourceFiles.complete(f.editor,ticket.id(),null));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM \"ResourceFile\" WHERE id=?",String.class,ticket.id()));
    }
    @Test void orderingAndLimitAreTaskScopedAndDoNotChangeTheReviewPipeline() {
        var f=fixture(false);var task=create(f);var other=create(f);var ids=new ArrayList<String>();
        for(int i=0;i<20;i++)ids.add(resourceService.add(f.owner,task.getId(),url("REFERENCES","https://example.com/"+i)).id());
        assertEquals(ErrorCode.TASK_RESOURCE_LIMIT,assertThrows(AppException.class,()->resourceService.add(f.owner,task.getId(),url("REFERENCES","https://example.com/21"))).getErrorCode());
        Collections.reverse(ids);assertEquals(ids,resourceService.order(f.owner,task.getId(),"REFERENCES",ids).stream().map(xyz.hustlytasker.task.resource.TaskResourceService.Item::id).toList());
        assertThrows(AppException.class,()->resourceService.delete(f.owner,other.getId(),ids.getFirst()));
        assertThrows(AppException.class,()->resourceService.add(f.editor,task.getId(),url("REFERENCES","https://example.com/denied")));
        assertEquals(task.getStatus(),taskService.getTask(f.owner,task.getId()).getStatus());
        assertThrows(AppException.class,()->resourceService.add(f.owner,task.getId(),url("BROLLS","   ")));
    }
    @Test void freeTextPersistsAcrossCreationReadAndEditForEveryResourceSlot() {
        var f=fixture(false);
        var inputs=List.of(url("RAW_FOOTAGE","Cảnh quay khách gửi"),url("BROLLS","drive.google.com/example"),
            url("COLLECT_FILES","Nhận file qua nhóm chat"),url("SUBMISSION_FOLDER","Bàn giao tại đây"),
            url("REFERENCES","Giữ màu xanh | mẫu cũ"),url("SCRIPT","<script>alert(1)</script>"));
        var task=taskService.createTask(f.owner,f.ws,xyz.hustlytasker.task.dto.request.CreateTaskRequest.builder()
            .title("Free-form resources").clientId(f.project).resourceItems(inputs).build());
        var read=taskService.getTask(f.owner,task.getId()).getResourceItems();
        assertEquals(6,read.size());
        for(var input:inputs)assertTrue(read.stream().anyMatch(item->item.slot().equals(input.slot())&&item.url().equals(input.url())));
        var raw=read.stream().filter(item->item.slot().equals("RAW_FOOTAGE")).findFirst().orElseThrow();
        resourceService.update(f.owner,task.getId(),raw.id(),url("RAW_FOOTAGE","Ghi chú mới — chưa có link"));
        assertTrue(resourceService.list(f.owner,task.getId()).stream().anyMatch(item->item.id().equals(raw.id())&&item.url().equals("Ghi chú mới — chưa có link")));
        var literal=resourceService.add(f.owner,task.getId(),url("BROLLS","javascript:alert(1)"));
        assertEquals("javascript:alert(1)",literal.url());
        assertEquals(task.getStatus(),taskService.getTask(f.owner,task.getId()).getStatus());
    }
    @Test void batchCreationAcceptsSharedFreeTextAndKeepsEachTasksItemsIndependent() {
        var f=fixture(false);
        var inputs=List.of(url("RAW_FOOTAGE","Cảnh quay tự do"),url("REFERENCES","Chưa có link tham khảo"));
        var rows=List.of(
            xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest.Row.builder().title("Free text A").clientId(f.project).resourceItems(inputs).build(),
            xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest.Row.builder().title("Free text B").clientId(f.project).resourceItems(inputs).build());
        var result=taskService.createTaskBatch(f.owner,f.ws,xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest.builder().rows(rows).build());
        assertEquals(2,result.getCount());
        var a=resourceService.list(f.owner,result.getTaskIds().getFirst());
        var b=resourceService.list(f.owner,result.getTaskIds().getLast());
        assertEquals(2,a.size());assertEquals(2,b.size());
        assertEquals(a.stream().map(xyz.hustlytasker.task.resource.TaskResourceService.Item::url).toList(),b.stream().map(xyz.hustlytasker.task.resource.TaskResourceService.Item::url).toList());
        assertNotEquals(a.getFirst().id(),b.getFirst().id());
        resourceService.delete(f.owner,result.getTaskIds().getFirst(),a.getFirst().id());
        assertEquals(2,resourceService.list(f.owner,result.getTaskIds().getLast()).size());
    }
    @Test void typedContentStillRequiresANonBlankBoundedValueAndOnePayload() {
        var f=fixture(false);var task=create(f);
        for(String value:List.of("", " \t\n ", "x".repeat(10001)))
            assertEquals(ErrorCode.TASK_RESOURCE_INVALID,assertThrows(AppException.class,()->resourceService.add(f.owner,task.getId(),url("BROLLS",value))).getErrorCode());
        assertEquals(ErrorCode.TASK_RESOURCE_INVALID,assertThrows(AppException.class,()->resourceService.add(f.owner,task.getId(),
            new xyz.hustlytasker.task.resource.TaskResourceService.Input("BROLLS","URL",null,"wrong-payload",null,null,null))).getErrorCode());
        assertTrue(resourceService.list(f.owner,task.getId()).isEmpty());
    }
    @Test void orphanCleanupDefaultsToDryRunAndLeavesPhysicalObjectsIntact() {
        var f=fixture(false);var ticket=ready(f,"orphan");
        db.update("UPDATE \"ResourceFile\" SET \"createdAt\"=CURRENT_TIMESTAMP-INTERVAL '3 days',\"expiresAt\"=CURRENT_TIMESTAMP-INTERVAL '2 days' WHERE id=?",ticket.id());
        String key=db.queryForObject("SELECT \"r2Key\" FROM \"ResourceFile\" WHERE id=?",String.class,ticket.id());
        assertTrue(janitor.sweep()>=1);
        assertTrue(r2.headObject(key).isPresent());
        assertEquals("READY",db.queryForObject("SELECT status FROM \"ResourceFile\" WHERE id=?",String.class,ticket.id()));
    }
    @Test void retryingAnAttachmentAfterALostResponseReusesTheSameItem() {
        var f=fixture(false);var task=create(f);var ticket=ready(f,"attach-retry");
        var one=resourceService.add(f.owner,task.getId(),file(ticket.id()));
        var two=resourceService.add(f.owner,task.getId(),file(ticket.id()));
        assertEquals(one.id(),two.id());assertEquals(1,resourceService.list(f.owner,task.getId()).size());
    }
    @Test void aBadBatchResourceIsRejectedBeforeNotificationsAndSkipInvalidStillCreatesGoodRows() {
        var f=fixture(false);var foreign=fixture(false);var ticket=ready(foreign,"batch-foreign");
        var good=xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest.Row.builder().title("Good resource row").clientId(f.project).assigneeId(f.editor)
            .resourceItems(List.of(url("BROLLS","https://example.com/broll"))).build();
        var bad=xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest.Row.builder().title("Foreign resource row").clientId(f.project).resourceItems(List.of(file(ticket.id()))).build();
        long before=tasks.count();int notices=db.queryForObject("SELECT count(*) FROM \"Notification\"",Integer.class);
        org.mockito.Mockito.clearInvocations(mail);
        assertThrows(AppException.class,()->taskService.createTaskBatch(f.owner,f.ws,xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest.builder().rows(List.of(good,bad)).build()));
        assertEquals(before,tasks.count());assertEquals(notices,db.queryForObject("SELECT count(*) FROM \"Notification\"",Integer.class));
        org.mockito.Mockito.verifyNoInteractions(mail);
        var result=taskService.createTaskBatch(f.owner,f.ws,xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest.builder().rows(List.of(good,bad)).skipInvalid(true).build());
        assertEquals(1,result.getCount());assertEquals(1,result.getSkipped().size());assertEquals(1,result.getSkipped().getFirst().getRowIndex());
        assertEquals(1,resourceService.list(f.owner,result.getTaskIds().getFirst()).size());
    }
    @Test void libraryReferencesResolveAgainstCurrentFolderAccessAndHideDeletedTargets() {
        var f=fixture(false);var task=create(f);
        db.update("UPDATE \"Task\" SET \"assigneeId\"=?,\"projectFolderId\"=? WHERE id=?",f.editor,f.folder,task.getId());
        var sibling=folderRows.save(ProjectFolder.builder().workspaceId(f.ws).clientId(f.project).name("Private folder").resourceMode("INDEPENDENT").build());
        String privateRoot=storage.ensureRoot(f.owner,f.ws,sibling.getId(),false);
        var asset=assets.save(ReviewAsset.builder().workspaceId(f.ws).folderId(privateRoot).name("Private notes.pdf").mediaKind(ReviewMediaKind.PDF).createdById(f.owner).build());
        var input=new xyz.hustlytasker.task.resource.TaskResourceService.Input("REFERENCES","LIBRARY_ASSET",null,null,asset.getId(),null,null);
        resourceService.add(f.owner,task.getId(),input);
        var hidden=resourceService.list(f.editor,task.getId()).getFirst();
        assertFalse(hidden.available());assertNull(hidden.url());assertEquals("Unavailable",hidden.label());
        assertTrue(resourceService.list(f.owner,task.getId()).getFirst().available());
        asset.setDeletedAt(LocalDateTime.now());assets.save(asset);
        assertFalse(resourceService.list(f.owner,task.getId()).getFirst().available());
    }
    @Test void uploadSizeMismatchAndRevokedDownloadNeverReturnAReadyOrReadableFile() {
        var f=fixture(false);var task=create(f);
        var ticket=resourceFiles.initiate(f.owner,null,new xyz.hustlytasker.review.resource.ResourceFileService.Initiate(f.ws,"wrong.txt","text/plain",4),"wrong-size");
        String stage=db.queryForObject("SELECT \"stagingKey\" FROM \"ResourceFile\" WHERE id=?",String.class,ticket.id());
        ((xyz.hustlytasker.review.storage.FakeR2Storage)r2).putForTest(stage,"wrong size","text/plain");
        assertThrows(AppException.class,()->resourceFiles.complete(f.owner,ticket.id(),null));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM \"ResourceFile\" WHERE id=?",String.class,ticket.id()));
        var valid=ready(f,"download-scope");resourceService.add(f.owner,task.getId(),file(valid.id()));
        db.update("UPDATE \"Task\" SET \"assigneeId\"=? WHERE id=?",f.editor,task.getId());
        assertNotNull(resourceFiles.download(f.editor,valid.id()));
        db.update("UPDATE \"Task\" SET \"assigneeId\"=? WHERE id=?",f.owner,task.getId());
        assertThrows(AppException.class,()->resourceFiles.download(f.editor,valid.id()));
        assertThrows(AppException.class,()->resourceFiles.initiate(f.owner,null,new xyz.hustlytasker.review.resource.ResourceFileService.Initiate(f.ws,"too-big.bin",null,2L*1024*1024*1024+1),"too-big"));
    }

}
