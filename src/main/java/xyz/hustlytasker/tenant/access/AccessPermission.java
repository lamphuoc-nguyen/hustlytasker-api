package xyz.hustlytasker.tenant.access;

import java.util.Optional;

/**
 * The seven per-person keys (SPEC.md §2.1.1). The three views take OFF / OWN / PROJECTS / WORKSPACE; money and the D1 edits
 * take OFF / PROJECTS / WORKSPACE — "own tasks" means nothing for them.
 */
public enum AccessPermission {
    VIEW_WORKLOAD,
    VIEW_CALENDAR,
    VIEW_ANALYTICS,
    /** Revenue, client price, profit, exchange rate and other people's wage. A person's own wage stays visible regardless. */
    VIEW_MONEY,
    EDIT_BRIEF,
    EDIT_LINKS,
    /** Includes reading the contact list inside the scope. */
    EDIT_CONTACTS;

    /** OWN is allowed for the three views only. */
    public boolean allowsOwn() {
        return this == VIEW_WORKLOAD || this == VIEW_CALENDAR || this == VIEW_ANALYTICS;
    }

    public boolean allows(AccessMode mode) {
        return mode != AccessMode.OWN || allowsOwn();
    }

    public static Optional<AccessPermission> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        for (AccessPermission p : values()) {
            if (p.name().equals(raw.trim().toUpperCase(java.util.Locale.ROOT))) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }
}
