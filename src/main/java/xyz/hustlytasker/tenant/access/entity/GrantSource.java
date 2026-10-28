package xyz.hustlytasker.tenant.access.entity;

/** {@code "MemberAccessGrant".source}. OWNER_DIRECT and MIGRATION share the Owner slot; DELEGATED has its own. */
public enum GrantSource {
    OWNER_DIRECT,
    DELEGATED,
    MIGRATION
}
