package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotBlank;

/**
 * VX-E04 — {@code status}: RESOLVED / OPEN for a comment; ACCEPTED / REJECTED for a suggestion (people who may edit
 * the text only — an accepted suggestion's replacement is written into the document by the same person's save).
 */
public record DocumentCommentStatusRequest(@NotBlank String status) {
}
