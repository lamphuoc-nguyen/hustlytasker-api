package xyz.hustlytasker.tenant.access;

import java.util.Optional;

/** How far one permission reaches (SPEC.md §2.1.1). Declaration order is from narrowest to widest. */
public enum AccessMode {
    OFF,
    /** Tasks whose assignee is the viewer (assigned to them or claimed by them). Views only. */
    OWN,
    /** A stored list of projects (Client ids), each covering its sub-clients. */
    PROJECTS,
    WORKSPACE;

    public static Optional<AccessMode> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        for (AccessMode m : values()) {
            if (m.name().equals(raw.trim().toUpperCase(java.util.Locale.ROOT))) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }
}
