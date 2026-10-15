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
class TaskPropertySetIntegrationTest {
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
    private xyz.hustlytasker.task.dto.response.TaskResponse create(F f,Object selection) {
        return taskService.createTask(f.owner,f.ws,xyz.hustlytasker.task.dto.request.CreateTaskRequest.builder()
            .title("Properties").clientId(f.project).propertySet(selection).build());
    }
    private TaskColumn column(F f,String name) {
        return columns.save(TaskColumn.builder().profileId(f.profile).clientId(f.project).name(name).type(TaskColumnType.TEXT).build());
    }
    @Test void minimalFullExplicitEmptyAndLegacyAreDifferent() {
        var f=fixture(false); var col=column(f,"Delivery notes");
        var minimal=create(f,"MINIMAL"); assertEquals(List.of("ASSIGNEE","DEADLINE"),minimal.getPropertySet());
        var full=create(f,null); assertTrue(full.getPropertySet().contains("col:"+col.getId())); assertEquals("FULL",full.getPropertySetOrigin());
        var empty=create(f,List.of()); assertTrue(empty.getPropertySet().isEmpty()); assertEquals("CUSTOM",empty.getPropertySetOrigin());
        var legacy=tasks.save(Task.builder().title("Legacy").workspaceId(f.ws).profileId(f.profile).clientId(f.project).status(xyz.hustlytasker.task.util.TaskStatusCatalog.WAITING_FOR_ASSIGN).build());
        var newer=column(f,"New custom column");
        assertTrue(taskService.getTask(f.owner,legacy.getId()).getPropertySet().contains("col:"+newer.getId()));
        assertFalse(taskService.getTask(f.owner,full.getId()).getPropertySet().contains("col:"+newer.getId()));
        assertNull(tasks.findById(legacy.getId()).orElseThrow().getPropertySet());
    }
    @Test void removeRetainsValuesAndWritingSameValueEnablesItAgain() {
        var f=fixture(false);var task=create(f,"MINIMAL");
        var updated=taskService.updateTask(f.owner,task.getId(),xyz.hustlytasker.task.dto.request.UpdateTaskRequest.builder()
            .type("Long form").version(task.getVersion()).build());
        assertTrue(updated.getPropertySet().contains("TASK_TYPE"));
        var hidden=propertyService.patch(f.owner,task.getId(),new xyz.hustlytasker.task.service.impl.TaskPropertyService.Patch(List.of(),List.of("TASK_TYPE")));
        assertEquals("Long form",hidden.getType()); assertFalse(hidden.getPropertySet().contains("TASK_TYPE"));
        var readded=taskService.updateTask(f.owner,task.getId(),xyz.hustlytasker.task.dto.request.UpdateTaskRequest.builder()
            .type("Long form").version(hidden.getVersion()).build());
        assertTrue(readded.getPropertySet().contains("TASK_TYPE"));
        assertEquals(task.getStatus(),readded.getStatus());
    }
    @Test void customValuesEnableTheirPropertyWithoutChangingOtherTaskSelections() {
        var f=fixture(false); var c=column(f,"Notes");var a=create(f,List.of());var b=create(f,List.of());
        columnService.setValue(f.owner,a.getId(),c.getId(),new xyz.hustlytasker.task.dto.request.SetTaskColumnValueRequest("Keep me"));
        assertEquals(List.of("col:"+c.getId()),taskService.getTask(f.owner,a.getId()).getPropertySet());
        propertyService.patch(f.owner,a.getId(),new xyz.hustlytasker.task.service.impl.TaskPropertyService.Patch(List.of(),List.of("col:"+c.getId())));
        assertEquals("Keep me",db.queryForObject("SELECT value FROM \"TaskColumnValue\" WHERE \"taskId\"=?",String.class,a.getId()));
        assertTrue(taskService.getTask(f.owner,b.getId()).getPropertySet().isEmpty());
    }
    @Test void unknownOrForeignPropertiesAreRefusedAndEditorsCannotExpandWriteRights() {
        var f=fixture(false);var other=fixture(false);var c=column(other,"Foreign");var task=create(f,"MINIMAL");
        assertEquals(ErrorCode.TASK_PROPERTY_UNKNOWN,assertThrows(AppException.class,()->create(f,List.of("col:"+c.getId()))).getErrorCode());
        assertThrows(AppException.class,()->propertyService.patch(f.owner,task.getId(),new xyz.hustlytasker.task.service.impl.TaskPropertyService.Patch(List.of("UNKNOWN"),List.of())));
        assertThrows(AppException.class,()->propertyService.patch(f.editor,task.getId(),new xyz.hustlytasker.task.service.impl.TaskPropertyService.Patch(List.of("PRICING"),List.of())));
        assertThrows(AppException.class,()->propertyService.patch(other.owner,task.getId(),new xyz.hustlytasker.task.service.impl.TaskPropertyService.Patch(List.of("PRICING"),List.of())));
        assertEquals(List.of("ASSIGNEE","DEADLINE"),taskService.getTask(f.owner,task.getId()).getPropertySet());
    }
}
