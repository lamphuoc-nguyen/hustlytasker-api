package xyz.hustlytasker.hq.dto.response;

import java.time.LocalDateTime;

/** An upload ticket: PUT the bytes to {@code uploadUrl} with the same Content-Type, then call complete with {@code fileId}. */
public record HqFileUploadResponse(String fileId, String uploadUrl, String contentType, LocalDateTime expiresAt) {
}
