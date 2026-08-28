package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;

/** F10 msg#37-39 — accept trả về {@code taskId} vừa tạo. */
@Builder
public record ClientRequestAcceptResponse(String requestId, String taskId, boolean success) {
}
