package xyz.hustlytasker.hq.entity;

/**
 * VX-R14 — who may open an HQ board. Two values on purpose: one allow rule, no deny layer on top of it, because an
 * allow list with exceptions is the arrangement whose outcome nobody can predict.
 */
public enum HqBoardVisibility {
    /** Everyone on the agency's team, now and whoever joins later — what every board was before V54. */
    TEAM,
    /** The people on the board's member list, plus the agency's admins and the board's creator. */
    MEMBERS
}
