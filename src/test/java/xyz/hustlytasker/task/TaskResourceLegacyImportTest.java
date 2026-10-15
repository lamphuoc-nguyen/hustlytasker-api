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
class TaskResourceLegacyImportTest {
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
    private void runImport() throws Exception {
        String sql=new String(getClass().getResourceAsStream("/db/migration/V97__task_resource_legacy_import.sql").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        db.execute(sql);
    }
    private Task legacy(F f,String raw,String refs,String collect,String submission) {
        return tasks.save(Task.builder().title("Legacy resources").workspaceId(f.ws).profileId(f.profile).clientId(f.project)
            .status(xyz.hustlytasker.task.util.TaskStatusCatalog.WAITING_FOR_ASSIGN).resources(raw).references(refs).collectFilesLink(collect).submissionFolder(submission).build());
    }
    @Test void sqlParserMatchesJavaAndKeepsOriginalColumnsIncludingScript() throws Exception {
        var f=fixture(false);
        String[][] examples={{null,null,null,null},{"https://example.com/raw","https://example.com/ref","https://example.com/collect",null},
            {"RAW: one | BROLL: two | SUBMISSION: three","REF:ref | SCRIPT:script",null,"three"},
            {"RAW: first | RAW: last | BROLL:\t broll \t| SUBMISSION:\t folder\t","REF:old | SCRIPT:\t script\t | REF:latest","",null},
            {"BROLL: unprefixed stays raw","SCRIPT: unprefixed stays ref",null,null}};
        var created=new ArrayList<Task>();
        for(var example:examples)created.add(legacy(f,example[0],example[1],example[2],example[3]));
        String original=db.queryForObject("SELECT md5(string_agg(to_jsonb(t)::text,chr(10) ORDER BY id)) FROM \"Task\" t WHERE \"workspaceId\"=?",String.class,f.ws);
        runImport();
        for(var task:created) {
            var expected=new HashSet<String>();
            var raw=xyz.hustlytasker.task.util.TaskResourceFormat.parseResources(task.getResources());
            var ref=xyz.hustlytasker.task.util.TaskResourceFormat.parseReferences(task.getReferences());
            String[][] parts={{"RAW_FOOTAGE",raw.linkRaw()},{"BROLLS",raw.linkBroll()},{"SUBMISSION_FOLDER",raw.submissionFolder()},{"REFERENCES",ref.referenceLink()},{"SCRIPT",ref.scriptLink()},{"COLLECT_FILES",task.getCollectFilesLink()},{"SUBMISSION_FOLDER",task.getSubmissionFolder()}};
            for(var part:parts)if(part[1]!=null&&!part[1].isBlank())expected.add(part[0]+"="+part[1]);
            var actual=new HashSet<>(db.queryForList("SELECT slot || '=' || url FROM \"TaskResourceItem\" WHERE \"taskId\"=?",String.class,task.getId()));
            assertEquals(expected,actual);
        }
        assertEquals(original,db.queryForObject("SELECT md5(string_agg(to_jsonb(t)::text,chr(10) ORDER BY id)) FROM \"Task\" t WHERE \"workspaceId\"=?",String.class,f.ws));
        long count=db.queryForObject("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"workspaceId\"=?",Long.class,f.ws);runImport();
        assertEquals(count,db.queryForObject("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"workspaceId\"=?",Long.class,f.ws));
        db.update("DELETE FROM \"TaskResourceItem\" WHERE \"taskId\"=?",created.get(1).getId());runImport();
        assertEquals(0,db.queryForObject("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=?",Integer.class,created.get(1).getId()));
    }
    @Test void internalLinksResolveOnlyWithinTheSameWorkspaceAndKnownOrigin() throws Exception {
        var f=fixture(false);var other=fixture(false);
        var own=storageFolders.save(ReviewFolder.builder().workspaceId(f.ws).name("Own").path("/Own").depth(0).build());
        var foreign=storageFolders.save(ReviewFolder.builder().workspaceId(other.ws).name("Foreign").path("/Foreign").depth(0).build());
        var ownTask=legacy(f,"https://hustlytasker.xyz/dashboard/files?folder="+own.getId(),null,null,null);
        var foreignTask=legacy(f,"/dashboard/files?folder="+foreign.getId(),null,null,null);
        var externalTask=legacy(f,"https://example.com/dashboard/files?folder="+own.getId(),null,null,null);
        runImport();
        assertEquals("LIBRARY_FOLDER",db.queryForObject("SELECT kind FROM \"TaskResourceItem\" WHERE \"taskId\"=?",String.class,ownTask.getId()));
        for(var task:List.of(foreignTask,externalTask))assertEquals("URL",db.queryForObject("SELECT kind FROM \"TaskResourceItem\" WHERE \"taskId\"=?",String.class,task.getId()));
    }
}
