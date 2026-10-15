package xyz.hustlytasker.tenant.access;

/** Where an effective permission came from (shown to the Owner so "role default" and an explicit choice never look alike). */
public enum PermissionSource {
    /** No Owner-slot row and no usable delegated row: the role's default (an OWNER is always here, at WORKSPACE). */
    ROLE_DEFAULT,
    /** The Owner set it for this person (including an explicit OFF). */
    OWNER,
    /** A Supervisor set it through an active delegation, clamped by that delegation and the Supervisor's own scope. */
    DELEGATED,
    /** Seeded by V89 for an existing ADMIN; the Owner's slot, shown as "Custom (migrated)". */
    MIGRATION
}
