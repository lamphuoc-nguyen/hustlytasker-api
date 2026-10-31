package xyz.hustlytasker.tenant;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.support.AbstractIntegrationTest;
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

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** GET /profiles/{id}/workspaces: every folder for the agency's owners and admins, only their own for anyone else. */
class ProfileFolderListAccessIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;

    private User inAgency(Profile agency, ProfileRole role) {
        String username = role + "_" + UUID.randomUUID();
        User user = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        if (agency != null) {
            profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(agency.getId()).role(role).build());
        }
        return user;
    }

    private Workspace folder(Profile agency, String name, WorkspaceStatus status) {
        return workspaceRepository.save(Workspace.builder().name(name).profileId(agency.getId()).status(status).build());
    }

    private void join(User user, Workspace folder, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(folder.getId()).role(role).build());
    }

    private ResultActions list(User user, Profile agency) throws Exception {
        return mockMvc.perform(get("/api/v1/profiles/" + agency.getId() + "/workspaces")
                .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion())));
    }

    private Set<String> names(User user, Profile agency) throws Exception {
        String body = list(user, agency).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> names = JsonPath.read(body, "$.data[*].name");
        return new HashSet<>(names);
    }

    private Profile agency() {
        return profileRepository.save(Profile.builder().name("FL_" + UUID.randomUUID()).build());
    }

    @Test
    void theAgencysOwnersAndAdminsSeeEveryFolderTheyAreNotIn() throws Exception {
        Profile agency = agency();
        folder(agency, "October", WorkspaceStatus.ACTIVE);
        folder(agency, "September", WorkspaceStatus.ACTIVE);

        assertEquals(Set.of("October", "September"), names(inAgency(agency, ProfileRole.OWNER), agency));
        assertEquals(Set.of("October", "September"), names(inAgency(agency, ProfileRole.ADMIN), agency));
    }

    @Test
    void aMemberOfTheAgencySeesOnlyTheFoldersTheyAreIn() throws Exception {
        Profile agency = agency();
        Workspace october = folder(agency, "October", WorkspaceStatus.ACTIVE);
        Workspace september = folder(agency, "September", WorkspaceStatus.ACTIVE);
        folder(agency, "Secret client", WorkspaceStatus.ACTIVE);
        User editor = inAgency(agency, ProfileRole.USER);
        User supervisor = inAgency(agency, ProfileRole.USER);
        join(editor, october, WorkspaceRole.MEMBER);
        join(supervisor, september, WorkspaceRole.ADMIN);

        assertEquals(Set.of("October"), names(editor, agency));
        assertEquals(Set.of("September"), names(supervisor, agency));
    }

    @Test
    void someoneInvitedToTheAgencyInNoFolderYetSeesNone() throws Exception {
        Profile agency = agency();
        folder(agency, "October", WorkspaceStatus.ACTIVE);

        assertEquals(Set.of(), names(inAgency(agency, ProfileRole.USER), agency));
    }

    @Test
    void someoneInTheFolderThroughAnAssignmentSeesThatFolder() throws Exception {
        Profile agency = agency();
        Workspace october = folder(agency, "October", WorkspaceStatus.ACTIVE);
        folder(agency, "September", WorkspaceStatus.ACTIVE);
        User assigned = inAgency(agency, ProfileRole.USER);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(assigned.getId()).workspaceId(october.getId())
                .role(WorkspaceRole.MEMBER).assignedOnly(true).build());

        assertEquals(Set.of("October"), names(assigned, agency));
    }

    @Test
    void aFolderInTheTrashIsNotListedEvenToItsMember() throws Exception {
        Profile agency = agency();
        Workspace trashed = folder(agency, "Trashed", WorkspaceStatus.SOFT_DELETED);
        User editor = inAgency(agency, ProfileRole.USER);
        join(editor, trashed, WorkspaceRole.MEMBER);

        assertEquals(Set.of(), names(editor, agency));
    }

    @Test
    void someoneOutsideTheAgencyGetsTheSameAnswerAsAnAgencyThatDoesNotExist() throws Exception {
        list(inAgency(null, ProfileRole.USER), agency()).andExpect(status().isNotFound());
    }
}
