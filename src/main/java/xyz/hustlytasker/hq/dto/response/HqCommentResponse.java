package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;

/** {@code canDelete}: the comment's author, or an agency admin. */
public record HqCommentResponse(String id, HqBoardResponse.Person author, String body, LocalDateTime createdAt,
                                boolean canDelete) {
}
