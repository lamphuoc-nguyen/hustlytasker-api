package xyz.hustlytasker.tenant;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileInvitation;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileInvitationRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Agency invites (V109, owner decision 2026-10-31; QA-OUTPUT/agency-invite/API-CONTRACT.md) on Postgres: invite, list, revoke, the
 * shared inbox, and what an answer leaves behind. Who may do it, one open invitation per person, expiry, and that joining the
 * agency gives no folder.
 */
class AgencyInvitationIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private ProfileInvitationRepository profileInvitationRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceInvitationRepository workspaceInvitationRepository;
    @Autowired private NotificationRepository notificationRepository;

    private User newUser(String prefix) {
        String suffix = UUID.randomUUID().toString();
        return userRepository.save(User.builder()
                .username(prefix + "_" + suffix)
                .email(prefix + "_" + suffix + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Profile newProfile() {
        return profileRepository.save(Profile.builder().name("Agency_" + UUID.randomUUID()).build());
    }

    private void grant(User user, Profile profile, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(role).build());
    }

    private User owner(Profile profile) {
        User owner = newUser("agency_owner");
        grant(owner, profile, ProfileRole.OWNER);
        return owner;
    }

    private ResultActions invite(User caller, Profile profile, String usernameOrEmail) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("usernameOrEmail", usernameOrEmail);
        body.put("message", "Join us");
        return mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/invitations").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private String inviteId(User caller, Profile profile, User target) throws Exception {
        String body = invite(caller, profile, target.getUsername()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("invitationId").asString();
    }

    private ResultActions answer(User caller, String invitationId, String verb) throws Exception {
        return mockMvc.perform(post("/api/v1/invitations/" + invitationId + "/" + verb).with(csrf())
                .header("Authorization", bearer(caller)));
    }

    private JsonNode inbox(User user) throws Exception {
        String body = mockMvc.perform(get("/api/v1/invitations/me").header("Authorization", bearer(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data");
    }

    private ProfileInvitation reload(String invitationId) {
        return profileInvitationRepository.findById(invitationId).orElseThrow();
    }

    @Test
    void anOwnerOrAdminInvites_aUserOrFolderSupervisorCannot() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User admin = newUser("agency_admin");
        grant(admin, profile, ProfileRole.ADMIN);
        User member = newUser("agency_member");
        grant(member, profile, ProfileRole.USER);
        User outsider = newUser("agency_outsider");

        invite(owner, profile, newUser("agency_t1").getUsername()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reinvite").value(false));
        invite(admin, profile, newUser("agency_t2").getEmail()).andExpect(status().isOk());
        invite(member, profile, newUser("agency_t3").getUsername())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
        invite(outsider, profile, newUser("agency_t4").getUsername())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
    }

    @Test
    void theProfileSaysWhoMayInvite() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User member = newUser("agency_flag_member");
        grant(member, profile, ProfileRole.USER);

        mockMvc.perform(get("/api/v1/profiles/me").header("Authorization", bearer(owner)))
                .andExpect(jsonPath("$.data[0].canInviteToAgency").value(true));
        mockMvc.perform(get("/api/v1/profiles/me").header("Authorization", bearer(member)))
                .andExpect(jsonPath("$.data[0].canInviteToAgency").value(false));
    }

    @Test
    void refusesWhoCannotBeInvited() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User already = newUser("agency_already");
        grant(already, profile, ProfileRole.USER);
        User client = newUser("agency_client");
        grant(client, profile, ProfileRole.CLIENT);

        invite(owner, profile, "nobody_" + UUID.randomUUID()).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1001));
        invite(owner, profile, already.getUsername()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1637));
        invite(owner, profile, client.getUsername()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1115));
        assertTrue(profileInvitationRepository.findByProfileIdOrderByCreatedAtDesc(profile.getId()).isEmpty());
    }

    @Test
    void theLookupIgnoresCaseAndSpaces_andTheTargetIsTold() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_norm");

        invite(owner, profile, "  " + target.getUsername().toUpperCase() + "  ").andExpect(status().isOk());

        assertTrue(notificationRepository.findAll().stream().anyMatch(n -> n.getUserId().equals(target.getId())
                && n.getType() == NotificationType.WORKSPACE_INVITATION_RECEIVED && n.getTitle().contains(profile.getName())));
    }

    @Test
    void invitingAgainRefreshesTheOpenInvitation() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_again");

        String first = inviteId(owner, profile, target);
        jdbc.update("UPDATE \"ProfileInvitation\" SET \"expiresAt\" = ? WHERE id = ?", LocalDateTime.now().plusDays(1), first);
        invite(owner, profile, target.getUsername()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.invitationId").value(first))
                .andExpect(jsonPath("$.data.reinvite").value(true));

        assertTrue(reload(first).getExpiresAt().isAfter(LocalDateTime.now().plusDays(13)));
        assertEquals(1, profileInvitationRepository.findByProfileIdOrderByCreatedAtDesc(profile.getId()).size());
    }

    @Test
    void anExpiredOpenInvitationIsClosedAndANewOneOpened() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_lapsed");

        String first = inviteId(owner, profile, target);
        jdbc.update("UPDATE \"ProfileInvitation\" SET \"expiresAt\" = ? WHERE id = ?", LocalDateTime.now().minusDays(1), first);
        String second = inviteId(owner, profile, target);

        assertFalse(first.equals(second));
        assertEquals(InvitationStatus.EXPIRED, reload(first).getStatus());
        assertEquals(InvitationStatus.PENDING, reload(second).getStatus());
    }

    @Test
    void acceptingGivesTheAgencyAndNoFolder() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        Workspace folder = workspaceRepository.save(Workspace.builder().name("Folder_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User target = newUser("agency_accept");

        String id = inviteId(owner, profile, target);
        answer(target, id, "accept").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scope").value("AGENCY"))
                .andExpect(jsonPath("$.data.workspaceId").isEmpty())
                .andExpect(jsonPath("$.data.profileId").value(profile.getId()))
                .andExpect(jsonPath("$.data.profileName").value(profile.getName()));

        assertEquals(InvitationStatus.ACCEPTED, reload(id).getStatus());
        assertEquals(ProfileRole.USER, profileAccessRepository.findByUserIdAndProfileId(target.getId(), profile.getId()).orElseThrow().getRole());
        assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), folder.getId()));
        assertTrue(notificationRepository.findAll().stream().anyMatch(n -> n.getUserId().equals(owner.getId())
                && n.getType() == NotificationType.WORKSPACE_INVITATION_ACCEPTED && n.getBody().contains(profile.getName())));

        // In the agency, with no folder: the list is empty and that is not an error.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/folders").header("Authorization", bearer(target)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/tasks").header("Authorization", bearer(target)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content.length()").value(0));

        answer(target, id, "accept").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1113));
    }

    @Test
    void someoneAlreadyInTheAgencyKeepsTheirRole() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_keeps");

        String id = inviteId(owner, profile, target);
        grant(target, profile, ProfileRole.ADMIN);

        answer(target, id, "accept").andExpect(status().isOk());
        assertEquals(ProfileRole.ADMIN, profileAccessRepository.findByUserIdAndProfileId(target.getId(), profile.getId()).orElseThrow().getRole());
    }

    @Test
    void aClientCannotAcceptAndTheInvitationStaysOpen() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_turned_client");

        String id = inviteId(owner, profile, target);
        grant(target, profile, ProfileRole.CLIENT);

        answer(target, id, "accept").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1115));
        assertEquals(InvitationStatus.PENDING, reload(id).getStatus());
    }

    @Test
    void anExpiredInvitationIsRefusedAndMarked() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_expired");

        String id = inviteId(owner, profile, target);
        jdbc.update("UPDATE \"ProfileInvitation\" SET \"expiresAt\" = ? WHERE id = ?", LocalDateTime.now().minusMinutes(1), id);

        assertEquals(0, inbox(target).size());
        answer(target, id, "accept").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1114));
        assertEquals(InvitationStatus.EXPIRED, reload(id).getStatus(), "written in its own transaction, past the refusal");
    }

    @Test
    void anotherPersonsInvitationReadsLikeNoInvitation() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_mine");
        User other = newUser("agency_not_mine");

        String id = inviteId(owner, profile, target);
        answer(other, id, "accept").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1112));
        answer(other, id, "decline").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1112));
        answer(other, UUID.randomUUID().toString(), "accept").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1112));
        assertEquals(InvitationStatus.PENDING, reload(id).getStatus());
    }

    @Test
    void decliningLeavesNoAccessAndTellsTheInviter() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_decline");

        String id = inviteId(owner, profile, target);
        answer(target, id, "decline").andExpect(status().isOk());

        assertEquals(InvitationStatus.DECLINED, reload(id).getStatus());
        assertFalse(profileAccessRepository.existsByUserIdAndProfileId(target.getId(), profile.getId()));
        assertTrue(notificationRepository.findAll().stream().anyMatch(n -> n.getUserId().equals(owner.getId())
                && n.getType() == NotificationType.WORKSPACE_INVITATION_DECLINED));
    }

    @Test
    void theInboxHoldsBothKindsNewestFirst_andSkipsATrashedAgency() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        Workspace folder = workspaceRepository.save(Workspace.builder().name("Folder_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User target = newUser("agency_inbox");
        WorkspaceInvitation folderInvitation = workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(folder.getId()).invitedUserId(target.getId()).invitedById(owner.getId())
                .role(WorkspaceRole.MEMBER).token(UUID.randomUUID().toString())
                .expiresAt(LocalDateTime.now().plusDays(3)).build());
        jdbc.update("UPDATE \"WorkspaceInvitation\" SET \"createdAt\" = ? WHERE id = ?", LocalDateTime.now().minusDays(1), folderInvitation.getId());
        String agencyInvitation = inviteId(owner, profile, target);

        JsonNode rows = inbox(target);
        assertEquals(2, rows.size());
        assertEquals(agencyInvitation, rows.get(0).path("id").asString());
        assertEquals("AGENCY", rows.get(0).path("scope").asString());
        assertTrue(rows.get(0).path("workspaceId").isNull());
        assertEquals(profile.getName(), rows.get(0).path("profileName").asString());
        assertEquals("MEMBER", rows.get(0).path("role").asString());
        assertEquals(folderInvitation.getId(), rows.get(1).path("id").asString());
        assertEquals("FOLDER", rows.get(1).path("scope").asString());
        assertEquals(folder.getName(), rows.get(1).path("workspaceName").asString());
        assertEquals(profile.getId(), rows.get(1).path("profileId").asString());

        Profile trashed = newProfile();
        User trashOwner = owner(trashed);
        String doomed = inviteId(trashOwner, trashed, target);
        jdbc.update("UPDATE \"Profile\" SET status = 'SOFT_DELETED' WHERE id = ?", trashed.getId());
        assertEquals(2, inbox(target).size());
        answer(target, doomed, "accept").andExpect(jsonPath("$.code").value(1227));
    }

    @Test
    void aFolderInvitationStillGoesThroughTheSameEndpoints() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        Workspace folder = workspaceRepository.save(Workspace.builder().name("Folder_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User target = newUser("agency_folder_still");
        WorkspaceInvitation invitation = workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(folder.getId()).invitedUserId(target.getId()).invitedById(owner.getId())
                .role(WorkspaceRole.MEMBER).token(UUID.randomUUID().toString())
                .expiresAt(LocalDateTime.now().plusDays(3)).build());

        answer(target, invitation.getId(), "accept").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scope").value("FOLDER"))
                .andExpect(jsonPath("$.data.workspaceId").value(folder.getId()))
                .andExpect(jsonPath("$.data.workspaceName").value(folder.getName()))
                .andExpect(jsonPath("$.data.profileId").value(profile.getId()))
                .andExpect(jsonPath("$.data.profileName").value(profile.getName()));
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), folder.getId()).orElseThrow();
        assertFalse(member.isAssignedOnly());
    }

    @Test
    void theAgencyListIsForAdminsAndNamesTheInvitee() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User member = newUser("agency_list_member");
        grant(member, profile, ProfileRole.USER);
        User open = newUser("agency_list_open");
        User answered = newUser("agency_list_answered");
        inviteId(owner, profile, open);
        answer(answered, inviteId(owner, profile, answered), "decline").andExpect(status().isOk());

        String base = "/api/v1/profiles/" + profile.getId() + "/invitations";
        mockMvc.perform(get(base).header("Authorization", bearer(owner))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
        mockMvc.perform(get(base).param("status", "PENDING").header("Authorization", bearer(owner))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].scope").value("AGENCY"))
                .andExpect(jsonPath("$.data[0].profileId").value(profile.getId()))
                .andExpect(jsonPath("$.data[0].invitedUsername").value(open.getUsername()))
                .andExpect(jsonPath("$.data[0].invitedUserEmail").value(open.getEmail()));
        mockMvc.perform(get(base).header("Authorization", bearer(member)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
    }

    @Test
    void revokingClosesTheInvitation_onceAndOnlyInItsOwnAgency() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        Profile otherAgency = newProfile();
        User otherOwner = owner(otherAgency);
        User target = newUser("agency_revoke");

        String id = inviteId(owner, profile, target);
        String revoke = "/api/v1/profiles/%s/invitations/" + id + "/revoke";
        mockMvc.perform(post(revoke.formatted(otherAgency.getId())).with(csrf()).header("Authorization", bearer(otherOwner)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1112));
        assertEquals(InvitationStatus.PENDING, reload(id).getStatus());

        mockMvc.perform(post(revoke.formatted(profile.getId())).with(csrf()).header("Authorization", bearer(owner))).andExpect(status().isOk());
        assertEquals(InvitationStatus.REVOKED, reload(id).getStatus());
        LocalDateTime respondedAt = reload(id).getRespondedAt();
        mockMvc.perform(post(revoke.formatted(profile.getId())).with(csrf()).header("Authorization", bearer(owner))).andExpect(status().isOk());
        assertEquals(respondedAt, reload(id).getRespondedAt(), "idempotent");

        assertEquals(0, inbox(target).size());
        answer(target, id, "accept").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1113));
    }

    @Test
    void removalFromTheAgencyClearsTheirInvitations_andTheyCanBeInvitedAgain() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_removed");

        answer(target, inviteId(owner, profile, target), "accept").andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + target.getId()).with(csrf())
                .header("Authorization", bearer(owner))).andExpect(status().isOk());

        assertTrue(profileInvitationRepository.findByProfileIdOrderByCreatedAtDesc(profile.getId()).isEmpty());
        assertFalse(profileAccessRepository.existsByUserIdAndProfileId(target.getId(), profile.getId()));
        answer(target, inviteId(owner, profile, target), "accept").andExpect(status().isOk());
    }

    @Test
    void everyStepLeavesAnActivityRow() throws Exception {
        Profile profile = newProfile();
        User owner = owner(profile);
        User target = newUser("agency_audit");

        String id = inviteId(owner, profile, target);
        invite(owner, profile, target.getUsername()).andExpect(status().isOk());
        answer(target, id, "accept").andExpect(status().isOk());

        List<String> actions = jdbc.queryForList("SELECT action FROM \"AuditLog\" WHERE \"profileId\" = ? AND \"targetType\" = "
                + "'ProfileInvitation' AND \"workspaceId\" IS NULL ORDER BY id", String.class, profile.getId());
        assertEquals(List.of("agency.invited", "agency.invite_resent", "agency.joined"), actions);
    }
}
