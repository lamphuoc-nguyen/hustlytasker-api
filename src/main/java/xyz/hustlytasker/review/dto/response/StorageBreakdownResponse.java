package xyz.hustlytasker.review.dto.response;

/**
 * Velox Storage (VX-D24): where an agency's stored bytes go, across ALL its workspaces — so a growing quota can be
 * explained, not just shown as a full bar.
 *
 * <ul>
 *   <li>{@code deliverablesBytes} — the current version of files attached to a task;</li>
 *   <li>{@code rawSourcesBytes} — the current version of files on no task (footage, brand assets);</li>
 *   <li>{@code oldVersionsBytes} — every version that isn't its file's current one;</li>
 *   <li>{@code commentImagesBytes} — images attached to review comments;</li>
 *   <li>{@code otherBytes} — live review bytes none of the above explains (should be 0; shown rather than hidden);</li>
 *   <li>{@code hqFilesBytes} — files on HQ items;</li>
 *   <li>{@code trashBytes} — deleted, restorable for {@code trashRetentionDays}, then purged.</li>
 * </ul>
 * {@code countedBytes} is what this agency adds to the plan's storage: everything but the trash. {@code byBrand} is the
 * live review bytes per brand (a project's files count towards its brand), biggest first; a null {@code clientId} is
 * the files on no client.
 */
public record StorageBreakdownResponse(
        long deliverablesBytes,
        long rawSourcesBytes,
        long oldVersionsBytes,
        long commentImagesBytes,
        long otherBytes,
        long hqFilesBytes,
        long trashBytes,
        long countedBytes,
        int trashRetentionDays,
        java.util.List<BrandUsage> byBrand
) {
    public record BrandUsage(String clientId, String name, long bytes, long files) {
    }
}
