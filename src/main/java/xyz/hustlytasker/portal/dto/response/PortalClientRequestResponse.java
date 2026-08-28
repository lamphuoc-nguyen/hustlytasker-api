package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;

@Builder
public record PortalClientRequestResponse(String requestId, boolean success) {
}
