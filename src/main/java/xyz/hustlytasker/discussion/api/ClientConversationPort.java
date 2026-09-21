package xyz.hustlytasker.discussion.api;

import java.time.LocalDateTime;
import java.util.List;

/**
 * VX-D30 — the portal's side of a brand's client conversation (the CLIENT channel). The portal resolves its link and
 * checks its permissions first; this only reads and writes the conversation of the brand the link was issued for.
 */
public interface ClientConversationPort {

    /** Oldest first; the page older than {@code before} (null = newest). */
    Page read(String profileId, Integer brandId, LocalDateTime before);

    /** Written by the client through {@code shareLinkId}, shown as {@code authorLabel}. */
    PortalMessage post(String profileId, Integer brandId, String shareLinkId, String authorLabel, String body);

    /** {@code fromClient}: written on the portal (by this or another link of the brand); else by the team. */
    record PortalMessage(String id, String body, LocalDateTime createdAt, boolean fromClient, String authorName) {
    }

    record Page(List<PortalMessage> messages, boolean hasMore) {
    }
}
