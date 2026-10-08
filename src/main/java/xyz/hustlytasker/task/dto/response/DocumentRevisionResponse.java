package xyz.hustlytasker.task.dto.response;

import java.time.LocalDateTime;

/** VX-E04 — "Version n" of a Document task. {@code html} is left out of the list and filled when one is opened. */
public record DocumentRevisionResponse(int number, String html, LocalDateTime createdAt, TaskDocumentResponse.Person createdBy) {
}
