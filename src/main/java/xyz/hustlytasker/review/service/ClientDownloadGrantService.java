package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.ClientDownloadGrantResponse;

/**
 * VX-R02 — under the MANUAL download policy, the team opens (or closes) downloads for one task. Whoever may put the
 * task in front of the client may also allow its download: an agency admin, or the assigned editor when the workspace's
 * team permissions let them send (VX-R01's {@code ReviewSendPolicy}).
 */
public interface ClientDownloadGrantService {

    ClientDownloadGrantResponse setGranted(String callerUserId, String taskId, boolean granted);
}
