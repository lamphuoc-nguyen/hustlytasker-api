package xyz.hustlytasker.task;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.util.ProfileMemberGuard;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Agency invites (V109, owner decision 2026-10-31): a task can be assigned to any active agency member, who joins its folder as
 * an Editor in the same transaction, and sees only their own tasks there. Every assignment path, who stays refused, what a failed
 * assignment leaves behind, what the person sees, and the two races.
 */
class AssignOutsiderIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceInvitationRepository workspaceInvitationRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private NotificationRepository notificationRepository;

    /** An agency with one folder and its admin (agency Owner, folder Owner). */
    private record Scene(Profile agency, Workspace folder, User admin) {
    }

    private Scene scene(String prefix) {
        Profile agency = profileRepository.save(Profile.builder().name(prefix + "_" + UUID.randomUUID()).build());
        Workspace folder = newFolder(agency);
        User admin = newUser(prefix + "_admin", UserRole.USER);
        grant(admin, agency, ProfileRole.OWNER);
        join(admin, folder, WorkspaceRole.OWNER);
        return new Scene(agency, folder, admin);
    }

    private Workspace newFolder(Profile agency) {
        return workspaceRepository.save(Workspace.builder().name("Folder_" + UUID.randomUUID())
                .profileId(agency.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    private User newUser(String prefix, UserRole role) {
        String suffix = UUID.randomUUID().toString();
        return userRepository.save(User.builder().username(prefix + "_" + suffix).email(prefix + "_" + suffix + "@example.com")
                .role(role).sessionVersion(0).build());
    }

    private void grant(User user, Profile agency, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(agency.getId()).role(role).build());
    }

    private void join(User user, Workspace folder, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(folder.getId()).role(role).build());
    }

    /** In the agency, in no folder. */
    private User outsider(Scene scene, String prefix) {
        User user = newUser(prefix, UserRole.USER);
        grant(user, scene.agency(), ProfileRole.USER);
        return user;
    }

    private Task waiting(Workspace folder) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(folder.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(0).build());
    }

    private Task assignedTo(Workspace folder, User editor) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(folder.getId())
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(editor.getId()).isArchived(false).version(0).build());
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private ResultActions as(User caller, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(csrf()).header("Authorization", bearer(caller)));
    }

    private ResultActions send(User caller, MockHttpServletRequestBuilder request, Object body) throws Exception {
        return as(caller, request.contentType("application/json").content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions assign(User caller, Task task, User assignee, int version) throws Exception {
        return send(caller, patch("/api/v1/tasks/" + task.getId() + "/assignee"),
                Map.of("assigneeId", assignee.getId(), "version", version));
    }

    private WorkspaceMember memberRow(User user, Workspace folder) {
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(user.getId(), folder.getId()).orElseThrow();
    }

    private boolean isMember(User user, Workspace folder) {
        return workspaceMemberRepository.existsByUserIdAndWorkspaceId(user.getId(), folder.getId());
    }

    private void assertJoinedAsAssignedOnly(User user, Workspace folder) {
        WorkspaceMember row = memberRow(user, folder);
        assertEquals(WorkspaceRole.MEMBER, row.getRole());
        assertTrue(row.isAssignedOnly());
        assertTrue(row.seesOnlyAssignedTasks());
    }

    private int auditRows(Scene scene, User joined) {
        return jdbc.queryForObject("SELECT count(*) FROM \"AuditLog\" WHERE \"workspaceId\" = ? AND action = "
                + "'member.added_by_assignment' AND \"targetId\" = ?", Integer.class, scene.folder().getId(), joined.getId());
    }

    @Test
    void assigningAnAgencyMemberAddsThemToTheFolder() throws Exception {
        Scene s = scene("join_assign");
        User editor = outsider(s, "join_assign_editor");
        Task task = waiting(s.folder());

        assign(s.admin(), task, editor, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").value(editor.getId()))
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.ASSIGNED));

        assertJoinedAsAssignedOnly(editor, s.folder());
        assertTrue(notificationRepository.existsByUserIdAndTaskIdAndType(editor.getId(), task.getId(), NotificationType.TASK_ASSIGNED));
        assertEquals(1, auditRows(s, editor));
        as(s.admin(), get("/api/v1/workspaces/" + s.folder().getId() + "/members")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.userId == '" + editor.getId() + "')].assignedOnly").value(true))
                .andExpect(jsonPath("$.data[?(@.userId == '" + s.admin().getId() + "')].assignedOnly").value(false));

        // A second task in the same folder changes nothing about the membership.
        assign(s.admin(), waiting(s.folder()), editor, 0).andExpect(status().isOk());
        assertEquals(1, auditRows(s, editor));
    }

    @Test
    void creatingATaskForThemAddsThemToo() throws Exception {
        Scene s = scene("join_create");
        User editor = outsider(s, "join_create_editor");

        send(s.admin(), post("/api/v1/workspaces/" + s.folder().getId() + "/tasks"),
                Map.of("title", "New", "assigneeId", editor.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").value(editor.getId()));

        assertJoinedAsAssignedOnly(editor, s.folder());
    }

    @Test
    void aBatchAddsItsOutsidersOnce() throws Exception {
        Scene s = scene("join_batch");
        User first = outsider(s, "join_batch_first");
        User second = outsider(s, "join_batch_second");

        send(s.admin(), post("/api/v1/workspaces/" + s.folder().getId() + "/tasks/batch"), Map.of("rows", List.of(
                Map.of("title", "One", "assigneeId", first.getId()),
                Map.of("title", "Two", "assigneeId", first.getId()),
                Map.of("title", "Three", "assigneeId", second.getId()),
                Map.of("title", "Four"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(4));

        assertJoinedAsAssignedOnly(first, s.folder());
        assertJoinedAsAssignedOnly(second, s.folder());
        assertEquals(1, auditRows(s, first));
    }

    @Test
    void aRefusedBatchAddsNobody_andASkippedRowDoesNotCount() throws Exception {
        Scene s = scene("join_batch_refused");
        User editor = outsider(s, "join_batch_refused_editor");
        User stranger = newUser("join_batch_refused_stranger", UserRole.USER);
        List<Map<String, Object>> rows = List.of(
                Map.of("title", "Good", "assigneeId", editor.getId()),
                Map.of("title", "Bad", "assigneeId", stranger.getId()));

        send(s.admin(), post("/api/v1/workspaces/" + s.folder().getId() + "/tasks/batch"), Map.of("rows", rows))
                .andExpect(status().isBadRequest());
        assertFalse(isMember(editor, s.folder()));

        send(s.admin(), post("/api/v1/workspaces/" + s.folder().getId() + "/tasks/batch"), Map.of("rows", rows, "skipInvalid", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.skipped.length()").value(1));
        assertTrue(isMember(editor, s.folder()));
        assertFalse(isMember(stranger, s.folder()));
    }

    @Test
    void aBulkAssignAddsThemOnceAndEachRowStandsAlone() throws Exception {
        Scene s = scene("join_bulk");
        User editor = outsider(s, "join_bulk_editor");
        Task fresh = waiting(s.folder());
        Task stale = waiting(s.folder());

        send(s.admin(), post("/api/v1/workspaces/" + s.folder().getId() + "/tasks/bulk/assign"), Map.of("assigneeId", editor.getId(),
                "items", List.of(Map.of("taskId", fresh.getId(), "version", 0), Map.of("taskId", stale.getId(), "version", 7))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(1));

        assertJoinedAsAssignedOnly(editor, s.folder());
        assertEquals(editor.getId(), taskRepository.findById(fresh.getId()).orElseThrow().getAssigneeId());
        assertNull(taskRepository.findById(stale.getId()).orElseThrow().getAssigneeId());
    }

    @Test
    void aFailedAssignmentAddsNobody() throws Exception {
        Scene s = scene("join_stale");
        User editor = outsider(s, "join_stale_editor");

        assign(s.admin(), waiting(s.folder()), editor, 9).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1128));

        assertFalse(isMember(editor, s.folder()));
        assertEquals(0, auditRows(s, editor), "the Activity log does not report a join that was undone");
    }

    @Test
    void anyoneOutsideTheAgencyStaysRefused() throws Exception {
        Scene s = scene("join_refused");
        User stranger = newUser("join_refused_stranger", UserRole.USER);
        User client = newUser("join_refused_client", UserRole.USER);
        grant(client, s.agency(), ProfileRole.CLIENT);
        User locked = newUser("join_refused_locked", UserRole.LOCKED);
        grant(locked, s.agency(), ProfileRole.USER);
        Scene other = scene("join_refused_other");
        User otherAgency = outsider(other, "join_refused_other_editor");

        for (User person : List.of(stranger, client, locked, otherAgency)) {
            assign(s.admin(), waiting(s.folder()), person, 0)
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1131));
            send(s.admin(), post("/api/v1/workspaces/" + s.folder().getId() + "/tasks"), Map.of("title", "No", "assigneeId", person.getId()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1131));
            assertFalse(isMember(person, s.folder()));
        }
    }

    @Test
    void anEditorCannotPullAnyoneIntoTheFolder() throws Exception {
        Scene s = scene("join_editor");
        User editor = outsider(s, "join_editor_caller");
        join(editor, s.folder(), WorkspaceRole.MEMBER);
        User other = outsider(s, "join_editor_other");

        assign(editor, assignedTo(s.folder(), editor), other, 0).andExpect(status().isForbidden());
        assertFalse(isMember(other, s.folder()));
    }

    @Test
    void aMemberKeepsTheirRowAndAnAgencyAdminJoinsOnlyAsEditor() throws Exception {
        Scene s = scene("join_member");
        User supervisor = outsider(s, "join_member_supervisor");
        join(supervisor, s.folder(), WorkspaceRole.ADMIN);
        User agencyAdmin = newUser("join_member_agency_admin", UserRole.USER);
        grant(agencyAdmin, s.agency(), ProfileRole.ADMIN);

        assign(s.admin(), waiting(s.folder()), supervisor, 0).andExpect(status().isOk());
        assertEquals(WorkspaceRole.ADMIN, memberRow(supervisor, s.folder()).getRole());
        assertFalse(memberRow(supervisor, s.folder()).isAssignedOnly());
        assertEquals(0, auditRows(s, supervisor));

        assign(s.admin(), waiting(s.folder()), agencyAdmin, 0).andExpect(status().isOk());
        assertEquals(WorkspaceRole.MEMBER, memberRow(agencyAdmin, s.folder()).getRole(), "an assignment never raises anyone");
    }

    @Test
    void assignedOnlyIsPerFolder() throws Exception {
        Scene s = scene("join_per_folder");
        User editor = outsider(s, "join_per_folder_editor");
        Workspace invitedTo = newFolder(s.agency());
        join(editor, invitedTo, WorkspaceRole.MEMBER);
        Task pooled = waiting(invitedTo);

        assign(s.admin(), waiting(s.folder()), editor, 0).andExpect(status().isOk());

        assertTrue(memberRow(editor, s.folder()).seesOnlyAssignedTasks());
        assertFalse(memberRow(editor, invitedTo).seesOnlyAssignedTasks());
        as(editor, get("/api/v1/tasks/" + pooled.getId())).andExpect(status().isOk());
    }

    @Test
    void theySeeOnlyTheirOwnTasksInTheFolder() throws Exception {
        Scene s = scene("join_sees");
        User editor = outsider(s, "join_sees_editor");
        Task mine = waiting(s.folder());
        assign(s.admin(), mine, editor, 0).andExpect(status().isOk());
        User colleague = outsider(s, "join_sees_colleague");
        join(colleague, s.folder(), WorkspaceRole.MEMBER);
        Task theirs = assignedTo(s.folder(), colleague);
        Task pooled = waiting(s.folder());
        String folder = s.folder().getId();

        as(editor, get("/api/v1/workspaces/" + folder + "/tasks")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].id").value(mine.getId()));
        as(editor, get("/api/v1/profiles/" + s.agency().getId() + "/tasks")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1));
        as(editor, get("/api/v1/tasks/" + mine.getId())).andExpect(status().isOk());
        as(editor, get("/api/v1/tasks/" + theirs.getId())).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1125));

        // The marketplace, open on this folder, does not exist for them: not listed, not readable, not claimable.
        assertTrue(s.folder().getMarketplaceOpen());
        as(editor, get("/api/v1/workspaces/" + folder + "/marketplace/tasks")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(0));
        as(editor, get("/api/v1/workspaces/" + folder + "/marketplace")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.marketplaceOpen").value(false));
        as(editor, get("/api/v1/profiles/" + s.agency().getId() + "/folders")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].marketplaceOpen").value(false));
        as(editor, get("/api/v1/tasks/" + pooled.getId())).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1125));
        send(editor, post("/api/v1/tasks/" + pooled.getId() + "/claim"), Map.of("version", 0))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1125));

        // A member invited to the folder sees what they always saw.
        as(colleague, get("/api/v1/workspaces/" + folder + "/marketplace/tasks")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1));
        as(colleague, get("/api/v1/workspaces/" + folder + "/marketplace")).andExpect(jsonPath("$.data.marketplaceOpen").value(true));
        as(colleague, get("/api/v1/tasks/" + pooled.getId())).andExpect(status().isOk());
    }

    @Test
    void aFolderInviteMakesThemAFullMember() throws Exception {
        Scene s = scene("join_upgrade");
        User editor = outsider(s, "join_upgrade_editor");
        Task pooled = waiting(s.folder());
        assign(s.admin(), waiting(s.folder()), editor, 0).andExpect(status().isOk());
        as(editor, get("/api/v1/tasks/" + pooled.getId())).andExpect(status().isNotFound());

        Map<String, Object> invite = new HashMap<>();
        invite.put("usernameOrEmail", editor.getUsername());
        invite.put("role", "MEMBER");
        send(s.admin(), post("/api/v1/workspaces/" + s.folder().getId() + "/invitations"), invite)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.directAdd").value(true));

        assertFalse(memberRow(editor, s.folder()).isAssignedOnly());
        as(editor, get("/api/v1/tasks/" + pooled.getId())).andExpect(status().isOk());

        // A full member is "already in this folder", as before.
        send(s.admin(), post("/api/v1/workspaces/" + s.folder().getId() + "/invitations"), invite)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1110));
    }

    @Test
    void acceptingAnOldFolderInviteMakesThemAFullMember() throws Exception {
        Scene s = scene("join_old_invite");
        User editor = outsider(s, "join_old_invite_editor");
        WorkspaceInvitation invitation = workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(s.folder().getId()).invitedUserId(editor.getId()).invitedById(s.admin().getId())
                .role(WorkspaceRole.MEMBER).token(UUID.randomUUID().toString()).status(InvitationStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusDays(3)).build());
        assign(s.admin(), waiting(s.folder()), editor, 0).andExpect(status().isOk());

        as(editor, post("/api/v1/invitations/" + invitation.getId() + "/accept")).andExpect(status().isOk());

        assertFalse(memberRow(editor, s.folder()).isAssignedOnly());
    }

    @Test
    void removalWorksAsForAnyone_andTheyCanBeAssignedAgainUntilTheyLeaveTheAgency() throws Exception {
        Scene s = scene("join_remove");
        User editor = outsider(s, "join_remove_editor");
        Task task = waiting(s.folder());
        assign(s.admin(), task, editor, 0).andExpect(status().isOk());

        as(s.admin(), delete("/api/v1/workspaces/" + s.folder().getId() + "/members/" + editor.getId())).andExpect(status().isOk());
        assertFalse(isMember(editor, s.folder()));
        assertEquals(editor.getId(), taskRepository.findById(task.getId()).orElseThrow().getAssigneeId(), "D13: they stay on their task");

        assign(s.admin(), waiting(s.folder()), editor, 0).andExpect(status().isOk());
        assertJoinedAsAssignedOnly(editor, s.folder());

        as(s.admin(), delete("/api/v1/profiles/" + s.agency().getId() + "/cross-team-access/" + editor.getId())).andExpect(status().isOk());
        assertFalse(isMember(editor, s.folder()));
        assign(s.admin(), waiting(s.folder()), editor, 0).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1131));
    }

    @Test
    void theOutsidersListIsForThoseWhoCanAssign() throws Exception {
        Scene s = scene("join_list");
        User zed = newUser("join_list_zed", UserRole.USER);
        zed.setDisplayName("Zed");
        userRepository.save(zed);
        grant(zed, s.agency(), ProfileRole.USER);
        User amy = newUser("join_list_amy", UserRole.USER);
        amy.setDisplayName("amy");
        userRepository.save(amy);
        grant(amy, s.agency(), ProfileRole.ADMIN);
        User member = outsider(s, "join_list_member");
        join(member, s.folder(), WorkspaceRole.MEMBER);
        User client = newUser("join_list_client", UserRole.USER);
        grant(client, s.agency(), ProfileRole.CLIENT);
        User locked = newUser("join_list_locked", UserRole.LOCKED);
        grant(locked, s.agency(), ProfileRole.USER);
        scene("join_list_other");

        String url = "/api/v1/workspaces/" + s.folder().getId() + "/assignable-outsiders";
        as(s.admin(), get(url)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].userId").value(amy.getId()))
                .andExpect(jsonPath("$.data[0].username").value(amy.getUsername()))
                .andExpect(jsonPath("$.data[0].displayName").value("amy"))
                .andExpect(jsonPath("$.data[1].userId").value(zed.getId()));
        as(member, get(url)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
        as(zed, get(url)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
    }

    /** Two admins assign at once: both succeed and the person joins once (ON CONFLICT DO NOTHING, no unique violation as a 500). */
    @Test
    void twoAssignmentsAtOnceAddThemOnce() throws Exception {
        Scene s = scene("join_race");
        User editor = outsider(s, "join_race_editor");
        List<Task> tasks = List.of(waiting(s.folder()), waiting(s.folder()), waiting(s.folder()), waiting(s.folder()));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (Task task : tasks) {
                Callable<Integer> call = () -> {
                    start.await();
                    return assign(s.admin(), task, editor, 0).andReturn().getResponse().getStatus();
                };
                results.add(pool.submit(call));
            }
            start.countDown();
            for (Future<Integer> result : results) {
                assertEquals(200, result.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        assertJoinedAsAssignedOnly(editor, s.folder());
        assertEquals(1, auditRows(s, editor));
    }

    /**
     * Removal from the agency holds the person's lock from before it reads their folders to its commit. An assignment arriving
     * meanwhile waits, then finds them gone: it can neither slip a folder row past the removal nor keep a removed person in a folder.
     */
    @Test
    void anAssignmentWaitsForARemovalAndFindsThemGone() throws Exception {
        Scene s = scene("join_lock");
        User editor = outsider(s, "join_lock_editor");
        Task task = waiting(s.folder());
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CompletableFuture<Void> removal = CompletableFuture.runAsync(() -> tx.executeWithoutResult(status -> {
            profileAccessRepository.acquireMemberLock(ProfileMemberGuard.memberLockKey(s.agency().getId(), editor.getId()));
            locked.countDown();
            try {
                assertTrue(release.await(30, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            profileAccessRepository.casDelete(editor.getId(), s.agency().getId(), ProfileRole.USER);
        }));
        assertTrue(locked.await(10, TimeUnit.SECONDS));

        CompletableFuture<Integer> assignment = CompletableFuture.supplyAsync(() -> {
            try {
                return assign(s.admin(), task, editor, 0).andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertThrows(TimeoutException.class, () -> assignment.get(1500, TimeUnit.MILLISECONDS), "the assignment waits for the lock");

        release.countDown();
        removal.get(30, TimeUnit.SECONDS);
        assertEquals(400, assignment.get(30, TimeUnit.SECONDS));
        assertFalse(isMember(editor, s.folder()));
        assertNull(taskRepository.findById(task.getId()).orElseThrow().getAssigneeId());
    }
}
