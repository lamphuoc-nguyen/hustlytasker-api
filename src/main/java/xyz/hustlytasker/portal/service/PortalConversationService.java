package xyz.hustlytasker.portal.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.discussion.api.ClientConversationPort;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;

import java.time.LocalDateTime;

/**
 * VX-D30 — the brand's conversation with the team, from the portal. A link reads the conversation of the brand it was
 * issued for; writing needs a link that may comment (Commenter or Approver). A guest's message is signed with their
 * email, anyone else's with the brand's name.
 */
@Service
@RequiredArgsConstructor
public class PortalConversationService {

    private final ClientConversationPort conversation;
    private final ClientShareLinkRepository shareLinkRepository;
    private final ClientRepository clientRepository;

    public ClientConversationPort.Page read(ShareLinkScope scope, LocalDateTime before) {
        return conversation.read(scope.profileId(), scope.rootClientId(), before);
    }

    public ClientConversationPort.PortalMessage post(ShareLinkScope scope, String body) {
        if (!scope.allowVideoComments()) {
            throw new AppException(ErrorCode.PORTAL_COMMENT_NOT_ALLOWED);
        }
        String label = shareLinkRepository.findById(scope.shareLinkId())
                .map(ClientShareLink::getGuestEmail)
                .filter(email -> email != null && !email.isBlank())
                .orElseGet(() -> clientRepository.findById(scope.rootClientId()).map(Client::getName).orElse("Client"));
        return conversation.post(scope.profileId(), scope.rootClientId(), scope.shareLinkId(), label, body);
    }
}
