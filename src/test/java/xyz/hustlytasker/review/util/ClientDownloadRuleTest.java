package xyz.hustlytasker.review.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.task.entity.Task;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VX-R02 under AFTER_APPROVAL (W1 fix) — approval is of a cut, never of everything on the task (principle 3, R5): the
 * task's APPROVED mark unlocks only the cuts that were ready when the client gave it in the portal.
 */
class ClientDownloadRuleTest {

    private static final LocalDateTime APPROVED_AT = LocalDateTime.of(2026, 10, 3, 14, 0);

    private static Task task(String clientReview, LocalDateTime reviewedAt) {
        return Task.builder().id("t").clientReview(clientReview).clientReviewedAt(reviewedAt).build();
    }

    private static ReviewVersion version(ReviewState state, LocalDateTime readyAt) {
        return ReviewVersion.builder().id("v").reviewState(state).readyAt(readyAt).build();
    }

    @Test
    void aCutTheClientApprovedOnTheLinkIsDownloadable() {
        assertTrue(ClientDownloadRule.approved(task(null, null), version(ReviewState.APPROVED, APPROVED_AT)));
    }

    @Test
    void aPortalApprovalCoversTheCutsThatWereReadyWhenItWasGiven() {
        assertTrue(ClientDownloadRule.approved(task("APPROVED", APPROVED_AT),
                version(ReviewState.AWAITING_REVIEW, APPROVED_AT.minusHours(1))));
    }

    /** A cut uploaded after the approval (V7 keeps the mark on a closed task, R1) was never seen by the client. */
    @Test
    void aCutReadyAfterThePortalApprovalStaysLocked() {
        assertFalse(ClientDownloadRule.approved(task("APPROVED", APPROVED_AT),
                version(ReviewState.AWAITING_REVIEW, APPROVED_AT.plusMinutes(5))));
    }

    /** An /r/ approval sets the mark without a time: a sibling output the client never approved stays locked. */
    @Test
    void aMarkFromTheReviewLinkDoesNotUnlockASiblingOutput() {
        assertFalse(ClientDownloadRule.approved(task("APPROVED", null),
                version(ReviewState.AWAITING_REVIEW, APPROVED_AT.minusDays(1))));
    }

    @Test
    void noApprovalAnywhereStaysLocked() {
        assertFalse(ClientDownloadRule.approved(task("AWAITING", APPROVED_AT), version(ReviewState.AWAITING_REVIEW,
                APPROVED_AT.minusDays(1))));
        assertFalse(ClientDownloadRule.approved(null, null));
    }
}
