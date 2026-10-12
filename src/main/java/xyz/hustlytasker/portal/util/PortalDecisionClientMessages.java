package xyz.hustlytasker.portal.util;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.event.PortalDecisionNotificationEvent;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.review.portal.PortalClientMessages;

/**
 * Status automation v2 §11 rows 11-8 / 11-9, client column (W5-D) — a client's decision in the PORTAL is confirmed to that
 * client: "we received your feedback" / "your approval is recorded", at the portal link's VERIFIED notify email (the only
 * address the portal knows the person by — the link itself belongs to a brand, not to a person). R1: a Request changes on
 * a closed task still gets its confirmation; nothing here looks at where the task went.
 *
 * <p>After the decision committed, off the request thread, and never throwing (§15). The address is read again here: a
 * client who unsubscribed (or changed the address) between the click and now is not written to. Who exactly receives it —
 * that address, or the invited contact who has it (contact wins) — is decided by {@code review}
 * ({@link PortalClientMessages}), which owns the client-message rules.
 */
@Slf4j
@Component
public class PortalDecisionClientMessages {

    private final ClientShareLinkRepository clientShareLinkRepository;
    private final PortalClientMessages portalClientMessages;
    private final String portalBaseUrl;

    public PortalDecisionClientMessages(ClientShareLinkRepository clientShareLinkRepository,
                                        PortalClientMessages portalClientMessages,
                                        @Value("${app.review.client-portal-base-url:http://localhost:3000}") String portalBaseUrl) {
        this.clientShareLinkRepository = clientShareLinkRepository;
        this.portalClientMessages = portalClientMessages;
        this.portalBaseUrl = portalBaseUrl.endsWith("/") ? portalBaseUrl.substring(0, portalBaseUrl.length() - 1)
                : portalBaseUrl;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDecision(PortalDecisionNotificationEvent event) {
        try {
            if (event.notifyEmail() == null || event.shareLinkId() == null || event.taskId() == null) {
                return; // no verified address on the link: nobody to confirm to
            }
            ClientShareLink link = clientShareLinkRepository.findById(event.shareLinkId()).orElse(null);
            if (link == null || link.getNotifyEmailVerifiedAt() == null || link.getNotifyEmail() == null
                    || link.getNotifyEmailUnsubToken() == null
                    || !link.getNotifyEmail().trim().equalsIgnoreCase(event.notifyEmail().trim())) {
                return;
            }
            portalClientMessages.decisionRecorded(new PortalClientMessages.PortalDecision(
                    event.workspaceId(),
                    event.taskId(),
                    event.decision() == PortalDecisionNotificationEvent.Decision.APPROVED,
                    link.getNotifyEmail(),
                    // The portal's own unsubscribe page (F09 D3: GET previews, POST unsubscribes).
                    portalBaseUrl + "/share/notify/unsubscribe?token=" + link.getNotifyEmailUnsubToken(),
                    "portal-decision:" + event.taskId() + ":" + event.shareLinkId() + ":" + event.decision() + ":"
                            + (event.decidedAt() == null ? "0" : String.valueOf(event.decidedAt().toEpochMilli()))));
        } catch (RuntimeException e) {
            log.error("W5-D: the portal decision on taskId={} could not be confirmed to the client", event.taskId(), e);
        }
    }
}
