package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.task.util.ClientLinkLookup;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Spec v2 §9.4 / R5 (W4) — the review module's answer to {@link ClientLinkLookup}: the task's client link
 * ({@link SharesServiceImpl#PRIMARY_SHARE_NAME}, the one Approve &amp; send creates) exists and the {@code /r/} gate would
 * open it — not revoked, not expired.
 */
@Component
@RequiredArgsConstructor
public class ClientLinkLookupImpl implements ClientLinkLookup {

    private final ShareLinkRepository shareLinkRepository;
    private final Clock clock;

    @Override
    public boolean hasLiveClientLink(String workspaceId, String taskId) {
        if (workspaceId == null || taskId == null) {
            return false;
        }
        return shareLinkRepository.existsLiveTaskShare(workspaceId, taskId, SharesServiceImpl.PRIMARY_SHARE_NAME,
                LocalDateTime.now(clock));
    }
}
