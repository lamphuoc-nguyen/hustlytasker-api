package xyz.hustlytasker.crm;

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

/** D3/D7/Q4/Q5: real transactions and database, no external object-store calls. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class FolderContentIntegrationTest {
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
    private FolderCopyService.Selection selection(boolean brief,List<String> links,List<String> pages,List<String> contacts,List<String> files) {
        return new FolderCopyService.Selection(brief,FolderCopyService.BriefMode.SKIP_IF_PRESENT,links,pages,contacts,files,FolderCopyService.VersionMode.LATEST);
    }
    private FolderCopyService.Result apply(F f,FolderCopyService.Selection s,String key) {
        var preview=copies.preview(f.owner,f.ws,f.folder,s);
        return copies.apply(f.owner,f.ws,f.folder,key,new FolderCopyService.ApplyRequest(s,preview.sourceHash()));
    }
    private String link(F f) {String id=UUID.randomUUID().toString(); db.update("INSERT INTO \"ProjectWorkspaceLink\" (id,\"workspaceId\",\"clientId\",\"profileId\",url,label,access) VALUES (?,?,?,?,?,?,?)",id,f.ws,f.project,f.profile,"https://example.com/reference","Reference","VIEW"); return id;}
    private String page(F f) {String id=UUID.randomUUID().toString(); db.update("INSERT INTO \"ClientPage\" (id,\"clientId\",\"profileId\",kind,title,content,section) VALUES (?,?,?,'DOCUMENT','Directions','Parent page','MANAGEMENT')",id,f.project,f.profile); return id;}
    private String contact(F f) {return contacts.createContact(f.owner,f.ws,f.project,ClientContactRequest.builder().name("Client").email("folder-client@example.com").emailEnabled(true).build()).getId();}
    private Task task(F f) {return tasks.save(Task.builder().workspaceId(f.ws).clientId(f.project).projectFolderId(f.folder).title("Folder task").status(xyz.hustlytasker.task.util.TaskStatusCatalog.ASSIGNED).assigneeId(f.editor).build());}
    private int count(String table) {return db.queryForObject("SELECT count(*) FROM \""+table+"\"",Integer.class);}
    private String hash(String table) {return db.queryForObject("SELECT md5(coalesce(string_agg(to_jsonb(t)::text,E'\\n' ORDER BY to_jsonb(t)::text),'')) FROM \""+table+"\" t",String.class);}
    private void error(ErrorCode code,Runnable action) {assertEquals(code,assertThrows(AppException.class,action::run).getErrorCode());}

    @Test void independentEmptyMeansEmptyAndSiblingContentNeverFallsBack() {
        var f=fixture(false); task(f);
        var response=resources.resources(f.editor,f.ws,f.folder);
        assertEquals("INDEPENDENT",response.mode()); assertNull(response.brief().getBrief()); assertTrue(response.links().isEmpty());
        assertTrue(response.pages().isEmpty()); assertFalse(response.contactsVisible()); assertNull(response.storageRootId());
        assertEquals("Parent brief",db.queryForObject("SELECT content FROM \"ProjectWorkspaceBrief\" WHERE \"workspaceId\"=? AND \"clientId\"=?",String.class,f.ws,f.project));
    }
    @Test void stagedCopyDoesNotChangeParentsTasksOrAudienceAndActivationKeepsItIndependent() {
        var f=fixture(true); var task=task(f); String link=link(f),page=page(f),contact=contact(f);
        String parent=hash("ProjectWorkspaceBrief"),links=hash("ProjectWorkspaceLink"),taskHash=hash("Task"),pages=hash("ClientPage");
        int invites=count("ClientInvite"),messages=count("ClientMessageDelivery"),notices=count("Notification");
        var result=apply(f,selection(true,List.of(link),List.of(page),List.of(contact),List.of()),"stage");
        assertEquals(4,result.items().size()); assertTrue(result.items().stream().allMatch(i->i.outcome().equals("COPIED")));
        assertNull(resources.resources(f.owner,f.ws,f.folder).brief());
        error(ErrorCode.PROJECT_FOLDER_NOT_ACTIVATED,()->resources.getBrief(f.owner,f.ws,f.folder));
        copies.activate(f.owner,f.ws,f.folder);
        assertEquals("Parent brief",resources.getBrief(f.owner,f.ws,f.folder).getBrief());
        assertEquals(1,resources.getLinks(f.owner,f.ws,f.folder).size()); assertEquals(1,resources.getPages(f.owner,f.ws,f.folder).size());
        var copied=contacts.listFolderContacts(f.owner,f.ws,f.folder,false).getFirst();
        assertNotEquals(contact,copied.getId()); assertFalse(copied.isEmailEnabled()); assertFalse(copied.isWhatsappEnabled()); assertFalse(copied.isSlackEnabled());
        assertFalse(copied.isSlackWebhookConfigured());
        assertNotEquals(contactRows.findById(contact).orElseThrow().getEmailUnsubscribeToken(),contactRows.findById(copied.getId()).orElseThrow().getEmailUnsubscribeToken());
        assertEquals(1,contacts.listContacts(f.owner,f.ws,f.project,null,false).size());
        assertEquals(parent,hash("ProjectWorkspaceBrief")); assertEquals(links,hash("ProjectWorkspaceLink")); assertEquals(pages,hash("ClientPage")); assertEquals(taskHash,hash("Task"));
        assertEquals(invites,count("ClientInvite")); assertEquals(messages,count("ClientMessageDelivery")); assertEquals(notices,count("Notification"));
        assertEquals(f.folder,tasks.findById(task.getId()).orElseThrow().getProjectFolderId());
        assertEquals(2,copies.inventory(f.owner,f.ws,f.folder).size());
    }
    @Test void lostResponseRetryCreatesNoDuplicatesAndCannotReuseKeyForAnotherSelection() {
        var f=fixture(false); String l=link(f); var s=selection(true,List.of(l),List.of(),List.of(),List.of());
        var preview=copies.preview(f.owner,f.ws,f.folder,s); var request=new FolderCopyService.ApplyRequest(s,preview.sourceHash());
        var one=copies.apply(f.owner,f.ws,f.folder,"retry",request);
        db.update("UPDATE \"ProjectWorkspaceBrief\" SET content='Changed later' WHERE \"workspaceId\"=?",f.ws);
        var two=copies.apply(f.owner,f.ws,f.folder,"retry",request);
        assertEquals(one,two); assertEquals(1,resources.getLinks(f.owner,f.ws,f.folder).size());
        error(ErrorCode.FOLDER_COPY_KEY_REUSED,()->copies.apply(f.owner,f.ws,f.folder,"retry",new FolderCopyService.ApplyRequest(selection(false,List.of(l),List.of(),List.of(),List.of()),preview.sourceHash())));
    }
    @Test void changedSourceRequiresANewPreviewAndWritesNothing() {
        var f=fixture(false); var s=selection(true,List.of(),List.of(),List.of(),List.of()); var p=copies.preview(f.owner,f.ws,f.folder,s);
        db.update("UPDATE \"ProjectWorkspaceBrief\" SET content='Changed' WHERE \"workspaceId\"=?",f.ws);
        error(ErrorCode.FOLDER_COPY_SOURCE_CHANGED,()->copies.apply(f.owner,f.ws,f.folder,"changed",new FolderCopyService.ApplyRequest(s,p.sourceHash())));
        assertNull(resources.getBrief(f.owner,f.ws,f.folder).getBrief());
    }
    @Test void defaultCopySkipsAnExistingBriefAndExplicitReplaceCanBeReverted() {
        var f=fixture(false); resources.saveBrief(f.owner,f.ws,f.folder,SetClientBriefRequest.builder().brief("Own brief").baseRevision(0L).build());
        var s=selection(true,List.of(),List.of(),List.of(),List.of()); var skipped=apply(f,s,"skip");
        assertEquals("SKIPPED_TARGET_HAS_CONTENT",skipped.items().getFirst().outcome());
        var replace=new FolderCopyService.Selection(true,FolderCopyService.BriefMode.REPLACE,List.of(),List.of(),List.of(),List.of(),null);
        var replaced=apply(f,replace,"replace"); assertEquals("Parent brief",resources.getBrief(f.owner,f.ws,f.folder).getBrief());
        copies.revert(f.owner,f.ws,f.folder,replaced.operationId()); assertEquals("Own brief",resources.getBrief(f.owner,f.ws,f.folder).getBrief());
    }
    @Test void revertKeepsUserEditsAndOnlyRemovesUntouchedCopies() {
        var f=fixture(false); var op=apply(f,selection(true,List.of(link(f)),List.of(page(f)),List.of(contact(f)),List.of()),"revert");
        var b=resources.getBrief(f.owner,f.ws,f.folder); resources.saveBrief(f.owner,f.ws,f.folder,SetClientBriefRequest.builder().brief("Edited after copy").baseRevision(b.getRevision()).build());
        var result=copies.revert(f.owner,f.ws,f.folder,op.operationId());
        assertEquals("KEPT_MODIFIED",result.items().stream().filter(i->i.section().equals("BRIEF")).findFirst().orElseThrow().outcome());
        assertEquals("Edited after copy",resources.getBrief(f.owner,f.ws,f.folder).getBrief());
        assertTrue(resources.getLinks(f.owner,f.ws,f.folder).isEmpty()); assertTrue(resources.getPages(f.owner,f.ws,f.folder).isEmpty());
        assertTrue(contacts.listFolderContacts(f.owner,f.ws,f.folder,false).isEmpty());
        error(ErrorCode.FOLDER_COPY_NOT_REVERTIBLE,()->copies.revert(f.owner,f.ws,f.folder,op.operationId()));
    }
    @Test void deactivateKeepsAllOwnDataAndReactivationRestoresIt() {
        var f=fixture(false); apply(f,selection(true,List.of(link(f)),List.of(),List.of(),List.of()),"deactivate");
        copies.deactivate(f.owner,f.ws,f.folder); assertEquals("PENDING",resources.resources(f.owner,f.ws,f.folder).mode());
        copies.activate(f.owner,f.ws,f.folder); assertEquals("Parent brief",resources.getBrief(f.owner,f.ws,f.folder).getBrief());
        assertEquals(1,resources.getLinks(f.owner,f.ws,f.folder).size());
    }
    @Test void editorCanReadOnlyAssignedFolderAndCannotSetUpOrCopyWithoutGrants() {
        var f=fixture(true); task(f);
        assertEquals("PENDING",resources.resources(f.editor,f.ws,f.folder).mode());
        error(ErrorCode.WORKSPACE_ACCESS_DENIED,()->copies.activate(f.editor,f.ws,f.folder));
        error(ErrorCode.WORKSPACE_ACCESS_DENIED,()->copies.preview(f.editor,f.ws,f.folder,selection(true,List.of(),List.of(),List.of(),List.of())));
        var other=fixture(false); error(ErrorCode.WORKSPACE_ACCESS_DENIED,()->resources.resources(f.editor,other.ws,other.folder));
        var sibling=folderRows.save(ProjectFolder.builder().workspaceId(f.ws).clientId(f.project).name("Sibling").build());
        error(ErrorCode.PROJECT_FOLDER_NOT_FOUND,()->resources.resources(f.editor,f.ws,sibling.getId()));
    }
    @Test void activationKeepsOnlyExistingInvitesAndDoesNotAdmitNewParentContacts() {
        var f=fixture(true); var t=task(f); var c=contactRows.findById(contact(f)).orElseThrow();
        String id=UUID.randomUUID().toString(); db.update("INSERT INTO \"ClientInvite\" (id,\"workspaceId\",\"contactId\",\"taskId\",\"tokenHash\",\"tokenEncrypted\") VALUES (?,?,?,?,?,?)",id,f.ws,c.getId(),t.getId(),UUID.randomUUID().toString(),"fixture-ciphertext");
        String before=hash("ClientInvite"); copies.activate(f.owner,f.ws,f.folder);
        var scope=brands.of(t,f.profile).orElseThrow(); var invite=ClientInvite.builder().id(id).build();
        assertFalse(scope.admits(c)); assertTrue(scope.admitsExisting(c,invite)); assertFalse(scope.admitsExisting(c,ClientInvite.builder().id("new").build()));
        assertEquals(before,hash("ClientInvite"));
    }
    @Test void bulkEmptyActivationRejectsStagedContentAtomically() {
        var f=fixture(true); apply(f,selection(true,List.of(),List.of(),List.of(),List.of()),"stage-bulk");
        error(ErrorCode.FOLDER_COPY_NOT_PERMITTED,()->copies.activateEmpty(f.owner,f.ws,List.of(f.folder)));
        assertEquals("PENDING",folderRows.findById(f.folder).orElseThrow().getResourceMode());
    }
    @Test void deletingFolderPreservesOwnContentAndUnfilesTasks() {
        var f=fixture(false); var t=task(f); apply(f,selection(true,List.of(),List.of(),List.of(),List.of()),"delete-folder");
        folders.delete(f.owner,f.ws,f.folder);
        assertTrue(folderRows.findById(f.folder).isEmpty()); assertNull(tasks.findById(t.getId()).orElseThrow().getProjectFolderId());
        assertEquals("Parent brief",db.queryForObject("SELECT content FROM \"ProjectFolderBrief\" WHERE \"projectFolderId\"=?",String.class,f.folder));
    }

    @Test void viewGrantDoesNotOpenResourcesDiscussionStorageOrSetup() {
        var f=fixture(false);
        xyz.hustlytasker.support.TestAccess.grant(db,f.ws,f.editor,"VIEW_WORKLOAD");
        var content=resources.resources(f.editor,f.ws,f.folder);
        assertFalse(content.briefVisible()); assertFalse(content.linksVisible()); assertFalse(content.pagesVisible()); assertFalse(content.filesVisible()); assertFalse(content.contactsVisible());
        error(ErrorCode.PROJECT_FOLDER_RESOURCE_NOT_FOUND,()->resources.getBrief(f.editor,f.ws,f.folder));
        error(ErrorCode.PROJECT_FOLDER_NOT_FOUND,()->discussion.thread(f.editor,f.ws,f.folder,null,null));
        error(ErrorCode.REVIEW_FOLDER_NOT_FOUND,()->storage.ensureRoot(f.editor,f.ws,f.folder,false));
        error(ErrorCode.WORKSPACE_ACCESS_DENIED,()->copies.preview(f.editor,f.ws,f.folder,selection(true,List.of(),List.of(),List.of(),List.of())));
    }
    @Test void briefGrantAllowsOnlyBriefAndRevocationBlocksAnOldRetry() {
        var f=fixture(false); xyz.hustlytasker.support.TestAccess.grant(db,f.ws,f.editor,"EDIT_BRIEF");
        var content=resources.resources(f.editor,f.ws,f.folder); assertTrue(content.briefVisible()); assertFalse(content.linksVisible()); assertFalse(content.pagesVisible());
        var s=selection(true,List.of(),List.of(),List.of(),List.of()); var preview=copies.preview(f.editor,f.ws,f.folder,s);
        var request=new FolderCopyService.ApplyRequest(s,preview.sourceHash()); copies.apply(f.editor,f.ws,f.folder,"editor-copy",request);
        db.update("DELETE FROM \"MemberAccessGrant\" WHERE \"workspaceId\"=? AND \"userId\"=?",f.ws,f.editor);
        error(ErrorCode.PROJECT_FOLDER_NOT_FOUND,()->copies.apply(f.editor,f.ws,f.folder,"editor-copy",request));
    }
    @Test void ownDiscussionStaysInsideFolderAndReferencesRemainReaderScoped() {
        var f=fixture(false); var own=task(f);
        var other=tasks.save(Task.builder().workspaceId(f.ws).clientId(f.project).projectFolderId(f.folder).title("Private sibling task").status(xyz.hustlytasker.task.util.TaskStatusCatalog.ASSIGNED).assigneeId(f.owner).build());
        var message=discussion.post(f.owner,f.ws,f.folder,new xyz.hustlytasker.discussion.dto.DiscussionDtos.PostMessageRequest("Folder only",List.of(f.editor),List.of(own.getId(),other.getId())));
        var thread=discussion.thread(f.editor,f.ws,f.folder,null,null); assertEquals(1,thread.messages().size()); assertEquals(message.id(),thread.messages().getFirst().id());
        assertTrue(thread.messages().getFirst().tasks().stream().filter(t->t.id().equals(own.getId())).findFirst().orElseThrow().available());
        assertFalse(thread.messages().getFirst().tasks().stream().filter(t->t.id().equals(other.getId())).findFirst().orElseThrow().available());
        error(ErrorCode.DISCUSSION_NOT_AUTHOR,()->discussion.delete(f.editor,f.ws,f.folder,message.id()));
        assertEquals(1,discussion.unread(f.editor,f.ws,f.folder).count()); discussion.markRead(f.editor,f.ws,f.folder); assertEquals(0,discussion.unread(f.editor,f.ws,f.folder).count());
        var sibling=folderRows.save(ProjectFolder.builder().workspaceId(f.ws).clientId(f.project).name("Other thread").build());
        assertTrue(discussion.thread(f.owner,f.ws,sibling.getId(),null,null).messages().isEmpty());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM \"ProjectMessage\" WHERE body='Folder only'",Integer.class));
    }
    private ReviewAsset sourceFile(F f) {
        var root=storageFolders.save(ReviewFolder.builder().workspaceId(f.ws).name("Review").path("/").depth(0).systemKey(xyz.hustlytasker.review.util.ReviewFolderPathResolver.rootSystemKey(f.ws)).createdById(f.owner).build());
        var parent=storageFolders.save(ReviewFolder.builder().workspaceId(f.ws).parentId(root.getId()).clientId(f.project.toString()).name("DentalSale").path("/DentalSale").depth(1).createdById(f.owner).build());
        var source=assets.save(ReviewAsset.builder().workspaceId(f.ws).folderId(parent.getId()).name("source.mp4").mediaKind(ReviewMediaKind.VIDEO).createdById(f.owner).build());
        for(int n=1;n<=3;n++) {
            var v=versions.save(ReviewVersion.builder().workspaceId(f.ws).assetId(source.getId()).versionNumber(n).fileName("source-"+n+".mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4").sizeBytes(100L)
                    .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW).r2Key("fixture/"+source.getId()+"/"+n).uploadedAt(LocalDateTime.now()).readyAt(LocalDateTime.now()).uploaderId(f.owner).build());
            source.setCurrentVersionId(v.getId());
        }
        return assets.save(source);
    }
    @Test void copyingAllVersionsAndLatestOnlyCreatesIndependentAssetsAndKeepsSharedBlobs() {
        var f=fixture(false); task(f); var source=sourceFile(f);
        var all=new FolderCopyService.Selection(false,null,List.of(),List.of(),List.of(),List.of(source.getId()),FolderCopyService.VersionMode.ALL);
        var result=apply(f,all,"all-versions"); String target=result.items().getFirst().targetId();
        assertNotNull(target); assertNotEquals(source.getId(),target);
        var copied=versions.findByWorkspaceIdAndAssetIdOrderByVersionNumberAsc(f.ws,target);
        assertEquals(3,copied.size()); assertEquals(3,new HashSet<>(copied.stream().map(ReviewVersion::getId).toList()).size());
        var original=versions.findByWorkspaceIdAndAssetIdOrderByVersionNumberAsc(f.ws,source.getId());
        assertEquals(original.stream().map(ReviewVersion::getR2Key).toList(),copied.stream().map(ReviewVersion::getR2Key).toList());
        assertNull(assets.findById(target).orElseThrow().getTaskId()); assertNull(assets.findById(target).orElseThrow().getClientId());
        var latest=apply(f,selection(false,List.of(),List.of(),List.of(),List.of(source.getId())),"latest-only");
        var latestVersions=versions.findByWorkspaceIdAndAssetIdOrderByVersionNumberAsc(f.ws,latest.items().getFirst().targetId());
        assertEquals(1,latestVersions.size()); assertEquals(1,latestVersions.getFirst().getVersionNumber()); assertEquals(original.getLast().getR2Key(),latestVersions.getFirst().getR2Key());
        copies.revert(f.owner,f.ws,f.folder,result.operationId());
        assertNull(assets.findById(source.getId()).orElseThrow().getDeletedAt());
        assertNull(assets.findById(latest.items().getFirst().targetId()).orElseThrow().getDeletedAt());
        assertNotNull(assets.findById(target).orElseThrow().getDeletedAt());
        assertTrue(fileScope.canSee(f.editor,f.ws,assets.findById(latest.items().getFirst().targetId()).orElseThrow()));
    }
    @Test void previewAndCopyOnlyBriefAndThreeOfTwentyFiles() {
        var f=fixture(false); var first=sourceFile(f);
        var sourceIds=new ArrayList<String>(); sourceIds.add(first.getId());
        for(int n=2;n<=20;n++) {
            var asset=assets.save(ReviewAsset.builder().workspaceId(f.ws).folderId(first.getFolderId())
                    .name("source-"+n+".mp4").mediaKind(ReviewMediaKind.VIDEO).createdById(f.owner).build());
            var version=versions.save(ReviewVersion.builder().workspaceId(f.ws).assetId(asset.getId()).versionNumber(1)
                    .fileName(asset.getName()).mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4").sizeBytes(100L)
                    .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                    .r2Key("fixture/"+asset.getId()).uploaderId(f.owner).build());
            asset.setCurrentVersionId(version.getId()); assets.save(asset); sourceIds.add(asset.getId());
        }
        assertEquals(20,copies.catalog(f.owner,f.ws,f.folder).source().files().size());
        var selected=List.of(sourceIds.get(0),sourceIds.get(9),sourceIds.get(19));
        var selection=selection(true,List.of(),List.of(),List.of(),selected);
        var preview=copies.preview(f.owner,f.ws,f.folder,selection);
        assertEquals(4,preview.items().size());
        var request=new FolderCopyService.ApplyRequest(selection,preview.sourceHash());
        var result=copies.apply(f.owner,f.ws,f.folder,"three-of-twenty",request);
        assertEquals(4,result.items().size());
        assertEquals(new HashSet<>(selected),new HashSet<>(result.items().stream().filter(i->i.section().equals("FILE")).map(FolderCopyService.Item::sourceId).toList()));
        assertEquals("Parent brief",resources.getBrief(f.owner,f.ws,f.folder).getBrief());
        assertEquals(20,copies.catalog(f.owner,f.ws,f.folder).source().files().size());
        assertEquals(result,copies.apply(f.owner,f.ws,f.folder,"three-of-twenty",request));
        assertEquals(3,db.queryForObject("SELECT count(*) FROM \"ReviewAsset\" a JOIN \"ReviewFolder\" r ON r.id=a.\"folderId\" WHERE r.\"projectFolderId\"=?",Integer.class,f.folder));
    }
    @Test void undoKeepsACopiedAssetWhenSomeoneAddedFeedback() {
        var f=fixture(false);var source=sourceFile(f);
        var result=apply(f,selection(false,List.of(),List.of(),List.of(),List.of(source.getId())),"feedback-after-copy");
        String target=result.items().getFirst().targetId();
        String version=assets.findById(target).orElseThrow().getCurrentVersionId();
        db.update("INSERT INTO \"ReviewComment\" (id,\"versionId\",body,\"authorId\",\"updatedAt\") VALUES (?,?,?,?,CURRENT_TIMESTAMP)",UUID.randomUUID().toString(),version,"Keep this feedback",f.owner);
        var reverted=copies.revert(f.owner,f.ws,f.folder,result.operationId());
        assertEquals("KEPT_MODIFIED",reverted.items().getFirst().outcome());
        assertNull(assets.findById(target).orElseThrow().getDeletedAt());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM \"ReviewComment\" WHERE \"versionId\"=?",Integer.class,version));
        assertNull(assets.findById(source.getId()).orElseThrow().getDeletedAt());
    }
}
