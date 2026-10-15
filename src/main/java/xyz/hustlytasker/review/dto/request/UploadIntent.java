package xyz.hustlytasker.review.dto.request;

/**
 * Video-review R6 (V14, spec §3.7) — what a library upload ({@code POST /review/uploads/initiate}) is meant to be, said by
 * the client instead of guessed from the file name.
 *
 * <ul>
 *   <li>{@link #NEW_ASSET}: always a new file in the target folder (or the root / task folder when none is named). A name
 *       already taken there gets a " (n)" suffix — never stacked onto the existing file.</li>
 *   <li>{@link #NEW_VERSION}: a new version of {@code assetId} (required; same media kind, else 1328).</li>
 * </ul>
 * Absent = the behaviour before R6 (a same-named file in the target folder becomes its next version), kept for MCP and
 * older clients.
 */
public enum UploadIntent {
    NEW_ASSET,
    NEW_VERSION
}
