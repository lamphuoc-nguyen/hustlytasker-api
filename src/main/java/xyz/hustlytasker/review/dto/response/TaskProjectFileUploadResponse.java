package xyz.hustlytasker.review.dto.response;

import java.time.LocalDateTime;

/** V61 — an upload ticket: PUT the bytes to {@code uploadUrl} with the same Content-Type, then complete {@code fileId}. */
public record TaskProjectFileUploadResponse(String fileId, String uploadUrl, String contentType, LocalDateTime expiresAt) {
}
