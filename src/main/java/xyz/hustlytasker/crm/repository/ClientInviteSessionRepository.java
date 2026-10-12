package xyz.hustlytasker.crm.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.crm.entity.ClientInviteSession;

import java.util.Collection;
import java.util.List;

@Repository
public interface ClientInviteSessionRepository extends JpaRepository<ClientInviteSession, String> {

    /** The sessions an invite opened — ended when the invite is revoked. */
    List<ClientInviteSession> findByWorkspaceIdAndInviteId(String workspaceId, String inviteId);

    /** The sessions of several invites (a contact being archived) — ids loaded from invites of the caller's profile. */
    @CrossWorkspaceQuery("by invite ids the caller loaded for one contact of its profile; they span its workspaces")
    List<ClientInviteSession> findByInviteIdIn(Collection<String> inviteIds);
}
