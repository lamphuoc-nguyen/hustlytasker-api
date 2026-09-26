package xyz.hustlytasker.review.dto.response;

import java.time.LocalDateTime;

/**
 * VX-R02 — a task's client download grant. {@code policy} is the agency's rule in force, so the page can say whether
 * the grant is what decides right now (it only does under MANUAL).
 */
public record ClientDownloadGrantResponse(String taskId, boolean granted, LocalDateTime grantedAt,
                                          String grantedById, String policy) {
}
