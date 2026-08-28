package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;

@Builder
public record PortalUnsubscribePreviewResponse(String maskedEmail, boolean alreadyUnsubscribed) {
}
