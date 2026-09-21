package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;

/** A saved document: the version to send with the next save, and that it now has unannounced changes. */
public record HqDocumentSavedResponse(int documentVersion, LocalDateTime documentUpdatedAt, boolean unannounced) {
}
