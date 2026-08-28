package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;

/** F09 E3 {@code downloadDocumentsViaToken} — một URL R2 đã ký, browser tải thẳng (bytes không qua VPS). */
@Builder
public record PortalDocumentLink(String versionId, String url) {
}
