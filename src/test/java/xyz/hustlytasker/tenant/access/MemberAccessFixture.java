package xyz.hustlytasker.tenant.access;

import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.auth.util.JwtUtil;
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

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Shared data and HTTP helpers for the R0 member-access integration tests (plain class, built per test class). */
final class MemberAccessFixture {

    final MockMvc mockMvc;
    private final JwtUtil jwtUtil;
    private final UserRepository userRepository;
    private final ProfileRepository profileRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    final JdbcTemplate jdbc;

    MemberAccessFixture(MockMvc mockMvc, JwtUtil jwtUtil, UserRepository userRepository, ProfileRepository profileRepository,
                        ProfileAccessRepository profileAccessRepository, WorkspaceRepository workspaceRepository,
                        WorkspaceMemberRepository workspaceMemberRepository, JdbcTemplate jdbc) {
        this.mockMvc = mockMvc;
        this.jwtUtil = jwtUtil;
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.profileAccessRepository = profileAccessRepository;
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.jdbc = jdbc;
    }

    /** A workspace with its profile and an OWNER who is also Profile OWNER. */
    record Team(Profile profile, Workspace workspace, User owner) {
        String ws() {
            return workspace.getId();
        }
    }

    Team team() {
        Profile profile = profileRepository.save(Profile.builder().name("AccessProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("Tháng 10/2026").profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(10).cycleYear(2026).build());
        User owner = user("owner");
        join(workspace, owner, WorkspaceRole.OWNER);
        profileRole(profile, owner, ProfileRole.OWNER);
        return new Team(profile, workspace, owner);
    }

    User user(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    User member(Team team, WorkspaceRole role) {
        User user = user(role.name().toLowerCase());
        join(team.workspace(), user, role);
        profileRole(team.profile(), user, ProfileRole.USER);
        return user;
    }

    void join(Workspace workspace, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(workspace.getId()).role(role).build());
    }

    void profileRole(Profile profile, User user, ProfileRole role) {
        profileAccessRepository.findByUserIdAndProfileId(user.getId(), profile.getId()).ifPresentOrElse(
                pa -> {
                    pa.setRole(role);
                    profileAccessRepository.save(pa);
                },
                () -> profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(role).build()));
    }

    /** A Client row of the profile ({@code parentId} null = brand/root). */
    int client(Profile profile, String name, Integer parentId) {
        Integer id = jdbc.queryForObject("INSERT INTO \"Client\" (name, \"profileId\", status, \"parentId\", \"updatedAt\") "
                + "VALUES (?, ?, 'ACTIVE', ?, now()) RETURNING id", Integer.class, name + "_" + UUID.randomUUID(), profile.getId(), parentId);
        return id;
    }

    String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    ResultActions me(Team team, User caller) throws Exception {
        return mockMvc.perform(get("/api/v1/workspaces/" + team.ws() + "/me/access").header("Authorization", bearer(caller)));
    }

    ResultActions list(Team team, User caller) throws Exception {
        return mockMvc.perform(get("/api/v1/workspaces/" + team.ws() + "/members/access").header("Authorization", bearer(caller)));
    }

    ResultActions grant(Team team, User caller, User target, String permission, String body) throws Exception {
        return mockMvc.perform(put("/api/v1/workspaces/" + team.ws() + "/members/" + target.getId() + "/access/" + permission)
                .with(csrf()).header("Authorization", bearer(caller)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions reset(Team team, User caller, User target, String permission) throws Exception {
        return mockMvc.perform(delete("/api/v1/workspaces/" + team.ws() + "/members/" + target.getId() + "/access/" + permission)
                .with(csrf()).header("Authorization", bearer(caller)));
    }

    ResultActions managed(Team team, User caller, User target, String body) throws Exception {
        return mockMvc.perform(put("/api/v1/workspaces/" + team.ws() + "/members/" + target.getId() + "/managed-projects")
                .with(csrf()).header("Authorization", bearer(caller)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions delegate(Team team, User caller, User target, String body) throws Exception {
        return mockMvc.perform(put("/api/v1/workspaces/" + team.ws() + "/members/" + target.getId() + "/delegation")
                .with(csrf()).header("Authorization", bearer(caller)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions revoke(Team team, User caller, User target) throws Exception {
        return mockMvc.perform(delete("/api/v1/workspaces/" + team.ws() + "/members/" + target.getId() + "/delegation")
                .with(csrf()).header("Authorization", bearer(caller)));
    }

    ResultActions changeRole(Team team, User caller, User target, WorkspaceRole role) throws Exception {
        return mockMvc.perform(patch("/api/v1/workspaces/" + team.ws() + "/members/" + target.getId() + "/role")
                .with(csrf()).header("Authorization", bearer(caller)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"" + role.name() + "\"}"));
    }

    static String mode(String mode) {
        return "{\"mode\":\"" + mode + "\"}";
    }

    static String projects(int... clientIds) {
        StringBuilder sb = new StringBuilder("{\"mode\":\"PROJECTS\",\"clientIds\":[");
        for (int i = 0; i < clientIds.length; i++) {
            sb.append(i == 0 ? "" : ",").append(clientIds[i]);
        }
        return sb.append("]}").toString();
    }

    static String ids(int... clientIds) {
        StringBuilder sb = new StringBuilder("{\"clientIds\":[");
        for (int i = 0; i < clientIds.length; i++) {
            sb.append(i == 0 ? "" : ",").append(clientIds[i]);
        }
        return sb.append("]}").toString();
    }
}
