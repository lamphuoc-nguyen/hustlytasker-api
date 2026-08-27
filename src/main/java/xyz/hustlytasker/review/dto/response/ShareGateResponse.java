package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * F08 B2 — one of the four gate states (#2-8). {@code allow*}/{@code showAllVersions} are only
 * populated when {@code status = OK}; the browser shouldn't learn the share's settings before it's
 * actually past the gate.
 */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShareGateResponse {
    private String status;
    private Boolean allowComments;
    private Boolean allowDownload;
    private Boolean showAllVersions;
}
