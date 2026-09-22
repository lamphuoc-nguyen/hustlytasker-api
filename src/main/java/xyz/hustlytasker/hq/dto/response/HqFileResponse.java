package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;

/** A file on an item. {@code canDelete}: whoever uploaded it, or an agency admin. */
public record HqFileResponse(String id, String fileName, String contentType, long sizeBytes,
                             HqBoardResponse.Person uploadedBy, LocalDateTime createdAt, boolean canDelete) {
}
