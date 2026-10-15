package xyz.hustlytasker.task.scope;

/**
 * The project / subfolder being viewed (SPEC.md §3.2). Both optional; a subfolder implies its project. The location is NOT a
 * grant: it only ever narrows the caller's effective scope (a subfolder A shows only A, even to a WORKSPACE-wide viewer).
 *
 * @param clientId        a project (a root brand covers its active sub-projects), or null
 * @param projectFolderId a subfolder of a project, or null
 */
public record ViewLocation(Integer clientId, String projectFolderId) {

    private static final ViewLocation NONE = new ViewLocation(null, null);

    public ViewLocation {
        projectFolderId = projectFolderId == null || projectFolderId.isBlank() ? null : projectFolderId.trim();
    }

    public static ViewLocation none() {
        return NONE;
    }

    public static ViewLocation of(Integer clientId, String projectFolderId) {
        return new ViewLocation(clientId, projectFolderId);
    }

    public boolean isSet() {
        return clientId != null || projectFolderId != null;
    }
}
