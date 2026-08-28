package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;

@Builder
public record PortalNotifySubscriptionResponse(String status, String message) {
}
