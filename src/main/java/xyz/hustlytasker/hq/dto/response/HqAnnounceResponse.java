package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;

/** "Notify team" done: when, and how many teammates were told (0 when nobody else is involved yet). */
public record HqAnnounceResponse(LocalDateTime announcedAt, int notified) {
}
