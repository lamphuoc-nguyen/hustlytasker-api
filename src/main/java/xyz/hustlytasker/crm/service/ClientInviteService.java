package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.response.ClientInviteLandingResponse;
import xyz.hustlytasker.crm.dto.response.ClientInviteResponse;

import java.util.List;

/**
 * W5-C — "Share -> Invite client": personal links to a task's review for contacts of its brand, and what happens when
 * one is opened. Staff calls need workspace OWNER/ADMIN on the task's workspace (an editor 403 · 1126, a task of another
 * workspace 404 · 1125 — the {@code TaskAccessGuard} pair).
 */
public interface ClientInviteService {

    /**
     * Invites each contact (must belong to the task's brand, and to its project when the contact is project-scoped; not
     * archived). A contact that already has a live invite on the task keeps it ({@code reused = true}). After commit, the
     * INVITE message goes to every enabled channel of each contact — a channel that already got this invite's message is
     * not messaged twice, so inviting again only reaches channels added since.
     */
    List<ClientInviteResponse> invite(String callerUserId, String taskId, List<String> contactIds);

    /** The task's invites, live and revoked, oldest first. No token, no link. */
    List<ClientInviteResponse> listInvites(String callerUserId, String taskId);

    /** Revokes the invite (idempotent): its link stops opening and the sessions it opened end. */
    void revoke(String callerUserId, String taskId, String inviteId);

    /**
     * Public — a personal link is opened. Live invite + live client link: a guest session for the contact on that link
     * ({@code READY}). Live invite, no live client link: {@code NOTHING_TO_REVIEW}, no content. Anything else (unknown
     * token, revoked invite, archived contact, workspace gone): 404 · 1591, no detail.
     */
    ClientInviteLandingResponse open(String token, String userAgent);
}
