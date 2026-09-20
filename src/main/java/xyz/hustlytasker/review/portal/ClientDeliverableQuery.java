package xyz.hustlytasker.review.portal;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Map;

/**
 * What a client sees on a deliverable card: the task's latest output at its current version — its number, size, when it
 * was uploaded, and a signed poster for a ready video. The caller decides which tasks a client may see (only ones sent
 * to them); this answers for exactly those ids, scoped to the given workspaces.
 */
public interface ClientDeliverableQuery {

    /** Keyed by task id; tasks with no output yet are absent. */
    Map<String, DeliverablePreview> previews(Collection<String> workspaceIds, Collection<String> taskIds);

    record DeliverablePreview(
            int versionNumber,
            Long sizeBytes,
            String mediaKind,
            Integer durationMs,
            LocalDateTime uploadedAt,
            /** Both null unless the version is a READY video. */
            String playbackId,
            String thumbnailToken
    ) {
    }
}
