package xyz.hustlytasker.onboarding;

/**
 * The four steps to a first review round, each true once it has really happened in this agency.
 *
 * @param brand          a brand exists
 * @param deliverable    a cut was uploaded on a task (review media)
 * @param clientAccess   a portal link or a review link was ever issued
 * @param clientFeedback the client reacted: approved or asked for changes, commented on the portal, or commented as a
 *                       guest on a review link
 * @param brandId        a client brand to continue with (the first one), or null
 * @param taskId         the newest task to upload a cut to, or null
 */
public record OnboardingProgress(
        boolean brand,
        boolean deliverable,
        boolean clientAccess,
        boolean clientFeedback,
        Integer brandId,
        String taskId
) {
}
