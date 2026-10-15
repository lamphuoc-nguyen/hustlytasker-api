package xyz.hustlytasker.tenant.access;

/** One key's resolved scope for one person, and which rule produced it. */
public record EffectivePermission(ScopeSpec scope, PermissionSource source) {

    public AccessMode mode() {
        return scope.mode();
    }
}
