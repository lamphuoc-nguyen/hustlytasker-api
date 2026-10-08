package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;

/** One line of history. {@code kind} is an {@code HqActivityKind} name; {@code detail} is display text or null. */
public record HqActivityResponse(String id, String kind, String detail, HqBoardResponse.Person actor,
                                 LocalDateTime createdAt) {
}
