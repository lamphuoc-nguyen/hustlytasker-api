package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.clientchannel.api.ClientAddresses;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.ClientContactRequest;
import xyz.hustlytasker.crm.dto.response.ClientContactResponse;
import xyz.hustlytasker.crm.dto.response.ClientContactUnsubscribeResponse;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.crm.entity.ClientInvite;
import xyz.hustlytasker.crm.repository.ClientContactRepository;
import xyz.hustlytasker.crm.repository.ClientInviteRepository;
import xyz.hustlytasker.crm.service.ClientContactService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class ClientContactServiceImpl implements ClientContactService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");
    private static final String ACTIVE_STATUS = "ACTIVE";

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ProfileAccessService profileAccessService;
    private final EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final ClientContactRepository contactRepository;
    private final ClientInviteRepository inviteRepository;
    private final ClientInviteAccess inviteAccess;
    private final ClientEmailOptOuts optOuts;
    private final ClientContactLinks links;
    private final AuditLogService auditLogService;
    private final Clock clock;

    /** The brand a path names, and the project when the path named one of its projects. */
    private record Scope(Client brand, Client project) {
    }

    @Override
    @Transactional(readOnly = true)
    public List<ClientContactResponse> listContacts(String callerUserId, String workspaceId, Integer clientId,
                                                    Integer projectId, boolean includeArchived) {
        // PII: OWNER/ADMIN only — an editor (MEMBER) or a CLIENT user is refused here, before any row is read.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = profileIdOf(workspaceId);
        Scope scope = scopeOf(clientId, profileId);
        Integer project = projectId != null ? requireProjectOf(scope.brand(), projectId, profileId).getId()
                : scope.project() == null ? null : scope.project().getId();
        return contactRepository.findByProfileIdAndClientIdOrderByNameAscIdAsc(profileId, scope.brand().getId()).stream()
                .filter(c -> includeArchived || !c.isArchived())
                .filter(c -> project == null || c.getProjectId() == null || project.equals(c.getProjectId()))
                .map(ClientContactResponse::fromEntity)
                .toList();
    }

    @Override
    @Transactional
    public ClientContactResponse createContact(String callerUserId, String workspaceId, Integer clientId,
                                               ClientContactRequest request) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        Scope scope = scopeOf(clientId, profileId);
        requireActive(scope.brand());
        ClientContact contact = ClientContact.builder()
                .profileId(profileId)
                .clientId(scope.brand().getId())
                .emailUnsubscribeToken(ClientContactLinks.newToken())
                .createdById(callerUserId)
                .build();
        apply(contact, request, scope.brand(), profileId, true);
        ClientContact saved = contactRepository.saveAndFlush(contact);
        audit(workspaceId, profileId, callerUserId, "crm.client_contact_created", saved.getId(),
                Map.of("clientId", saved.getClientId(), "channels", channelNames(saved)));
        return ClientContactResponse.fromEntity(saved);
    }

    @Override
    @Transactional
    public ClientContactResponse updateContact(String callerUserId, String workspaceId, Integer clientId,
                                               String contactId, ClientContactRequest request) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        Scope scope = scopeOf(clientId, profileId);
        requireActive(scope.brand());
        ClientContact contact = loadContact(contactId, profileId, scope.brand());
        if (contact.isArchived()) {
            throw new AppException(ErrorCode.CLIENT_CONTACT_ARCHIVED);
        }
        Integer projectBefore = contact.getProjectId();
        apply(contact, request, scope.brand(), profileId, false);
        ClientContact saved = contactRepository.saveAndFlush(contact);
        if (!Objects.equals(projectBefore, saved.getProjectId())) {
            // W5 review fix: narrowed to another project — the tasks it no longer fits stop admitting it everywhere
            // (open, messages); the sessions and unlocks its links already opened there end as well.
            inviteAccess.endWhereNoLongerEligible(profileId,
                    inviteRepository.findByContactIdAndRevokedAtIsNull(saved.getId()), saved);
        }
        audit(workspaceId, profileId, callerUserId, "crm.client_contact_updated", saved.getId(),
                Map.of("clientId", saved.getClientId(), "channels", channelNames(saved)));
        return ClientContactResponse.fromEntity(saved);
    }

    @Override
    @Transactional
    public void archiveContact(String callerUserId, String workspaceId, Integer clientId, String contactId) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        Scope scope = scopeOf(clientId, profileId);
        // FOR UPDATE (W5 review fix): a personal-link open reads the contact FOR SHARE, so it either finished before this
        // — and its session is among those ended below — or it waits and then finds the contact archived.
        ClientContact contact = contactRepository.findForUpdate(contactId, profileId, scope.brand().getId())
                .orElseThrow(() -> new AppException(ErrorCode.CLIENT_CONTACT_NOT_FOUND));
        if (contact.isArchived()) {
            return; // already archived: same answer twice
        }
        contact.setArchivedAt(LocalDateTime.now(clock));
        contactRepository.saveAndFlush(contact);
        // Their personal links stop opening at once (the open path checks the contact); sessions those links already
        // opened end too, with the unlocks of a password link — archiving someone must take their access away, not just
        // stop new links. (The /r/ slug a client already landed on is the task's client link: revoke or rotate it.)
        List<String> inviteIds = inviteRepository.findByContactIdAndRevokedAtIsNull(contact.getId()).stream()
                .map(ClientInvite::getId).toList();
        inviteAccess.endAccess(inviteIds);
        audit(workspaceId, profileId, callerUserId, "crm.client_contact_archived", contact.getId(),
                Map.of("clientId", contact.getClientId(), "liveInvites", inviteIds.size()));
    }

    @Override
    @Transactional(readOnly = true)
    public ClientContactUnsubscribeResponse previewUnsubscribe(String token) {
        ClientContact contact = byUnsubscribeToken(token);
        return new ClientContactUnsubscribeResponse(maskEmail(contact.getEmail()), contact.getEmailUnsubscribedAt() != null);
    }

    @Override
    @Transactional
    public ClientContactUnsubscribeResponse unsubscribe(String token) {
        ClientContact contact = byUnsubscribeToken(token);
        // W5 review fix (V74): the opt-out belongs to the ADDRESS within the agency's profile — recorded there, and
        // copied onto every contact of the profile with it by conditional UPDATEs (never an entity save, so a concurrent
        // edit of the contact cannot write a stale "not opted out" back). A contact without an address: just its row.
        if (contact.getEmail() != null) {
            optOuts.optOut(contact.getProfileId(), contact.getEmail(), contact.getId(), LocalDateTime.now(clock));
        } else {
            optOuts.markContact(contact.getId(), LocalDateTime.now(clock));
        }
        if (contact.getEmailUnsubscribedAt() == null) {
            AUDIT_LOG.info("event=CLIENT_CONTACT_EMAIL_UNSUBSCRIBED contactId={} profileId={}", contact.getId(),
                    contact.getProfileId());
        }
        return new ClientContactUnsubscribeResponse(maskEmail(contact.getEmail()), true);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /**
     * Writes every field of the request onto the contact, validated: addresses normalised (email lower-cased, phone to
     * E.164), the Slack webhook checked against SSRF and encrypted, each toggle only with its address, the project inside
     * the brand.
     */
    private void apply(ClientContact contact, ClientContactRequest request, Client brand, String profileId,
                       boolean creating) {
        String email = null;
        if (request.getEmail() != null && !request.getEmail().isBlank()) {
            email = ClientAddresses.normalizeEmail(request.getEmail());
            if (email == null) {
                throw new AppException(ErrorCode.CLIENT_CONTACT_INVALID_EMAIL);
            }
        }
        String phone = null;
        if (request.getPhone() != null && !request.getPhone().isBlank()) {
            phone = ClientAddresses.normalizePhone(request.getPhone());
            if (phone == null) {
                throw new AppException(ErrorCode.CLIENT_CONTACT_INVALID_PHONE);
            }
        }
        String webhook = request.getSlackWebhookUrl();
        boolean clearWebhook = webhook != null && webhook.isBlank();
        boolean newWebhook = webhook != null && !webhook.isBlank();
        if (newWebhook && !ClientAddresses.isSlackWebhook(webhook)) {
            throw new AppException(ErrorCode.CLIENT_CONTACT_INVALID_SLACK_WEBHOOK);
        }
        boolean hasWebhook = newWebhook || (!creating && !clearWebhook && contact.getSlackWebhookEncrypted() != null);
        boolean emailOn = Boolean.TRUE.equals(request.getEmailEnabled());
        boolean whatsappOn = Boolean.TRUE.equals(request.getWhatsappEnabled());
        boolean slackOn = Boolean.TRUE.equals(request.getSlackEnabled());
        if ((emailOn && email == null) || (whatsappOn && phone == null) || (slackOn && !hasWebhook)) {
            throw new AppException(ErrorCode.CLIENT_CONTACT_CHANNEL_NEEDS_ADDRESS);
        }
        Integer projectId = request.getProjectId() == null ? null
                : requireProjectOf(brand, request.getProjectId(), profileId).getId();

        if (creating || !Objects.equals(contact.getEmail(), email)) {
            // W5 review fix (V74): the opt-out belongs to the address — a newly set address carries its own: none, or the
            // one it gave before in this profile (edited away and back, archived and re-created, a second contact).
            contact.setEmailUnsubscribedAt(email == null ? null : optOuts.optedOutAt(profileId, email).orElse(null));
        }
        contact.setName(request.getName().trim());
        contact.setEmail(email);
        contact.setPhoneE164(phone);
        if (newWebhook) {
            String trimmed = webhook.trim();
            contact.setSlackWebhookEncrypted(links.encrypt(trimmed));
            contact.setSlackWebhookLast4(trimmed.substring(trimmed.length() - 4));
        } else if (clearWebhook) {
            contact.setSlackWebhookEncrypted(null);
            contact.setSlackWebhookLast4(null);
        }
        contact.setEmailEnabled(emailOn);
        contact.setWhatsappEnabled(whatsappOn);
        contact.setSlackEnabled(slackOn);
        contact.setProjectId(projectId);
        contact.setNote(request.getNote() == null || request.getNote().isBlank() ? null : request.getNote().trim());
    }

    /** Same IDOR order, profile-admin rule and plan write lock as every ClientService / ClientLinkService write. */
    private String authorizeWrite(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = profileIdOf(workspaceId);
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        entitlementsService.assertWriteAllowed(profileId);
        return profileId;
    }

    private String profileIdOf(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }

    /** The brand of the path's client (itself, or its parent for a project). Another profile's id reads as missing. */
    private Scope scopeOf(Integer clientId, String profileId) {
        Client client = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (client.getParentId() == null) {
            return new Scope(client, null);
        }
        Client brand = clientRepository.findByIdAndProfileId(client.getParentId(), profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        return new Scope(brand, client);
    }

    private Client requireProjectOf(Client brand, Integer projectId, String profileId) {
        return clientRepository.findByIdAndProfileId(projectId, profileId)
                .filter(p -> brand.getId().equals(p.getParentId()))
                .orElseThrow(() -> new AppException(ErrorCode.CLIENT_CONTACT_PROJECT_INVALID));
    }

    private ClientContact loadContact(String contactId, String profileId, Client brand) {
        return contactRepository.findByIdAndProfileIdAndClientId(contactId, profileId, brand.getId())
                .orElseThrow(() -> new AppException(ErrorCode.CLIENT_CONTACT_NOT_FOUND));
    }

    private ClientContact byUnsubscribeToken(String token) {
        if (token == null || token.isBlank()) {
            throw new AppException(ErrorCode.CLIENT_CONTACT_UNSUBSCRIBE_INVALID);
        }
        return contactRepository.findByEmailUnsubscribeToken(token.trim())
                .orElseThrow(() -> new AppException(ErrorCode.CLIENT_CONTACT_UNSUBSCRIBE_INVALID));
    }

    private static void requireActive(Client client) {
        if (!ACTIVE_STATUS.equals(client.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
    }

    private static List<String> channelNames(ClientContact contact) {
        return ClientContactLinks.channels(contact).stream().map(Enum::name).toList();
    }

    /** {@code someone@example.com} -> {@code s*****e@example.com}, same shape as the guest unsubscribe preview. */
    static String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return null;
        }
        String local = email.substring(0, email.indexOf('@'));
        String domain = email.substring(email.indexOf('@'));
        if (local.length() <= 2) {
            return local.charAt(0) + "*" + domain;
        }
        return local.charAt(0) + "*****" + local.charAt(local.length() - 1) + domain;
    }

    private void audit(String workspaceId, String profileId, String callerUserId, String action, String contactId,
                       Map<String, Object> after) {
        try {
            // No PII in the audit row: which contact, which brand, which channels — not the addresses.
            auditLogService.record(workspaceId, profileId, callerUserId, action, "ClientContact", contactId, null, after);
        } catch (RuntimeException e) {
            log.warn("crm.client_contact.audit_write_failed action={}", action, e);
        }
    }
}
