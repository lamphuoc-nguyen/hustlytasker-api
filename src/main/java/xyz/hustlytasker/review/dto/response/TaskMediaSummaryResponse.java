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
    }
}
