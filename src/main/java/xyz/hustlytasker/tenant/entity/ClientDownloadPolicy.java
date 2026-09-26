package xyz.hustlytasker.tenant.entity;

/**
 * VX-R02 — when a client may download a deliverable. One rule for the whole workspace, read by the guest review link
 * ({@code /r/}) and by the client portal; staff-made share links keep their own per-link flags.
 */
public enum ClientDownloadPolicy {

    /** Anything the client can see, they can download. */
    ALWAYS,

    /** Only work the client has approved — the default. */
    AFTER_APPROVAL,

    /** Nothing, until someone on the team opens downloads for that task ({@code Task.clientDownloadGranted}). */
    MANUAL
}
