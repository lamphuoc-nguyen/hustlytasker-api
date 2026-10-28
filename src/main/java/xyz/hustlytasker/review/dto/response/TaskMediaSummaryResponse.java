package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * Velox task row — what the review side knows about one task: how many live outputs (assets) it has, the highest current
 * version number among them, and a poster for the first READY video (Mux playback id + signed thumbnail token, same pair
 * the explorer returns), its duration, and how much review feedback is still open. Tasks with no outputs are simply absent
 * from the response.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskMediaSummaryResponse {

    private String taskId;
    private int outputCount;
    /** Highest {@code versionNumber} among the outputs' current versions; {@code null} if none has a version yet. */
    private Integer latestVersion;
    private String playbackId;
    private String thumbnailToken;
    /** Length of the poster video, when the pipeline measured it. */
    private Integer durationMs;
    /** Unresolved top-level review comments across the outputs' current versions. */
    private int openFeedbackCount;
    /**
     * UX core-flow B6 — unresolved, live top-level review comments on EVERY live version (not trashed) of every live output:
     * notes left on v1 that nobody closed still count once v2 is the head. Internal and client alike, replies excluded —
     * the same rule as {@link #openFeedbackCount}, which keeps its meaning (current versions only).
     */
    private int openFeedbackAllVersions;
    /** Every live output, oldest first — the board card's "expand variants" list. */
    private List<Output> outputs;

    /** One deliverable (asset) of the task at its current version — a separate output, not an older cut. */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Output {
        private String assetId;
        private String name;
        private String mediaKind;
        /** {@code null} while the first upload has no version yet. */
        private Integer versionNumber;
        private String playbackId;
        private String thumbnailToken;
        private Integer durationMs;
        private int openFeedbackCount;
        /** UX core-flow B6 — this output's open feedback on all its live versions (see the task-level field). */
        private int openFeedbackAllVersions;
        /**
         * VX-E10 — the output's own saved decisions, read from the server on every load (never inferred from the task's
         * column): {@code statusId} is the team's ("Hoàn tất" = approved), {@code reviewState} the client's verdict on
         * the current version (AWAITING_REVIEW / APPROVED / CHANGES_REQUESTED). Both null before a first version.
         */
        private String statusId;
        private String reviewState;
        /** VX-E10 — the current version's frame size, for "16:9" / "9:16"; null when not measured (images, PDFs, old rows). */
        private Integer width;
        private Integer height;
        /**
         * VX-E11 — when the team approved the CURRENT version, if its latest team decision on it was an approval. Kept
         * apart from {@code statusId} on purpose: sending a parent to the client clears the outputs' decisions (the
         * client decides afresh), and a lone "Pending" must not read as if the team's approval were lost.
         */
        private java.time.LocalDateTime teamApprovedAt;
    }
}
