package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.entity.CommentVisibility;
import xyz.hustlytasker.portal.entity.TaskComment;
import xyz.hustlytasker.portal.repository.TaskCommentRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * An unassigned task is a pool an editor may open only while the folder's marketplace is open. With it closed, the task answers an
 * editor as a task that doesn't exist, on every read, however they got its link.
 */
class ClosedMarketplaceAccessIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskCommentRepository commentRepository;

    private record Scene(User admin, User editor, Workspace folder, Task pool, Task own) {
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private Task task(Workspace folder, String title, String status, User assignee) {
        return taskRepository.save(Task.builder().title(title).workspaceId(folder.getId()).status(status)
                .assigneeId(assignee == null ? null : assignee.getId()).isArchived(false).version(0).build());
    }

    private Scene scene(boolean marketplaceOpen) {
        Profile agency = profileRepository.save(Profile.builder().name("CM_" + UUID.randomUUID()).build());
        Workspace folder = workspaceRepository.save(Workspace.builder().name("CM_WS_" + UUID.randomUUID()).profileId(agency.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(marketplaceOpen).build());
        User admin = newUser("admin");
        User editor = newUser("editor");
        for (User user : List.of(admin, editor)) {
            profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(agency.getId()).role(ProfileRole.USER).build());
            workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(folder.getId())
                    .role(user == admin ? WorkspaceRole.ADMIN : WorkspaceRole.MEMBER).build());
        }
        return new Scene(admin, editor, folder, task(folder, "Pool", TaskStatusCatalog.WAITING_FOR_ASSIGN, null),
                task(folder, "Own", TaskStatusCatalog.IN_PROGRESS, editor));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private ResultActions read(User user, String path) throws Exception {
        return mockMvc.perform(get(path).header("Authorization", bearer(user)));
    }

    private ResultActions claim(User user, Task task) throws Exception {
        return mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/claim").with(csrf()).header("Authorization", bearer(user))
                .contentType(MediaType.APPLICATION_JSON).content("{\"version\":" + task.getVersion() + "}"));
    }

    private Map<String, Object> unreadCounts(User user, Workspace folder, Task... tasks) throws Exception {
        var request = get("/api/v1/workspaces/" + folder.getId() + "/comments/unread-counts").header("Authorization", bearer(user));
        for (Task task : tasks) {
            request.param("taskIds", task.getId());
            commentRepository.save(TaskComment.builder().taskId(task.getId()).authorType("STAFF").authorUserId(user.getId())
                    .visibility(CommentVisibility.INTERNAL).body("Hello").createdAt(LocalDateTime.now()).build());
        }
        return JsonPath.read(mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.data");
    }

    @Test
    void anOpenMarketplaceKeepsItsPoolReadable() throws Exception {
        Scene s = scene(true);

        read(s.editor(), "/api/v1/tasks/" + s.pool().getId()).andExpect(status().isOk());
        read(s.editor(), "/api/v1/tasks/" + s.pool().getId() + "/resources").andExpect(status().isOk());
        assertTrue(unreadCounts(s.editor(), s.folder(), s.pool()).containsKey(s.pool().getId()));
    }

    @Test
    void aClosedMarketplaceHidesItsUnassignedTasksOnEveryRead() throws Exception {
        Scene s = scene(false);

        String missing = read(s.editor(), "/api/v1/tasks/" + UUID.randomUUID()).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        for (String path : List.of("", "/resources", "/comments", "/tags", "/project-files")) {
            read(s.editor(), "/api/v1/tasks/" + s.pool().getId() + path).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(ErrorCode.TASK_NOT_FOUND.getCode()));
        }
        assertEquals(JsonPath.<Integer>read(missing, "$.code"), ErrorCode.TASK_NOT_FOUND.getCode(), "the same answer as a task that doesn't exist");
        assertFalse(unreadCounts(s.editor(), s.folder(), s.pool()).containsKey(s.pool().getId()));
    }

    @Test
    void closingLeavesAnEditorsOwnTasksAndTheFoldersManagersAlone() throws Exception {
        Scene s = scene(false);

        read(s.editor(), "/api/v1/tasks/" + s.own().getId()).andExpect(status().isOk());
        read(s.admin(), "/api/v1/tasks/" + s.pool().getId()).andExpect(status().isOk());
        assertTrue(unreadCounts(s.editor(), s.folder(), s.own()).containsKey(s.own().getId()));
        assertTrue(unreadCounts(s.admin(), s.folder(), s.pool()).containsKey(s.pool().getId()));
    }

    @Test
    void aClaimOnAClosedMarketplaceSaysItIsClosed() throws Exception {
        Scene s = scene(false);

        claim(s.editor(), s.pool()).andExpect(jsonPath("$.code").value(ErrorCode.TASK_MARKETPLACE_CLOSED.getCode()));

        assertNull(taskRepository.findById(s.pool().getId()).orElseThrow().getAssigneeId());
    }

    @Test
    void anotherEditorsTaskAnswersTheSameOnEveryRead() throws Exception {
        Scene s = scene(true);
        User colleague = newUser("colleague");
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(colleague.getId()).workspaceId(s.folder().getId())
                .role(WorkspaceRole.MEMBER).build());
        Task theirs = task(s.folder(), "Theirs", TaskStatusCatalog.IN_PROGRESS, colleague);

        for (String path : List.of("", "/resources", "/comments", "/tags", "/project-files")) {
            read(s.editor(), "/api/v1/tasks/" + theirs.getId() + path).andExpect(status().isNotFound());
        }
    }

    @Test
    void theSwitchTakesEffectAtOnce() throws Exception {
        Scene s = scene(true);
        read(s.editor(), "/api/v1/tasks/" + s.pool().getId()).andExpect(status().isOk());

        s.folder().setMarketplaceOpen(false);
        workspaceRepository.save(s.folder());
        read(s.editor(), "/api/v1/tasks/" + s.pool().getId()).andExpect(status().isNotFound());

        s.folder().setMarketplaceOpen(true);
        workspaceRepository.save(s.folder());
        read(s.editor(), "/api/v1/tasks/" + s.pool().getId()).andExpect(status().isOk());
        claim(s.editor(), s.pool()).andExpect(status().isOk());
    }
}
