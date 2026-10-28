package xyz.hustlytasker.task.scope;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;

/**
 * What money one viewer may see, from their effective {@code VIEW_MONEY} (SPEC.md §2.1.3, P05). Resolved per request, never
 * cached (P08).
 *
 * <ul>
 *   <li>{@link #clientMoney(Integer)} — revenue, client price, profit, exchange rate of a record of that project.</li>
 *   <li>{@link #wage(Integer, String)} — a task's editor pay ({@code wageVND}, {@code value}, {@code editorAmount}):
 *       client money of its project, or the viewer's own task ("a person's own wage stays visible exactly as today").</li>
 * </ul>
 *
 * <p>Money never opens a view or a project: a field is shown only on a record already returned by a scope the viewer is
 * entitled to.
 *
 * @param viewerUserId  the caller (their own task's wage is always theirs to see)
 * @param workspaceWide VIEW_MONEY = WORKSPACE
 * @param clientIds     VIEW_MONEY = PROJECTS: the covered projects, expanded through sub-projects; empty otherwise
 */
public record MoneyVisibility(String viewerUserId, boolean workspaceWide, Set<Integer> clientIds) {

    public MoneyVisibility {
        clientIds = clientIds == null ? Set.of() : Set.copyOf(clientIds);
    }

    /** No money at all (only the viewer's own wage). */
    public static MoneyVisibility none(String viewerUserId) {
        return new MoneyVisibility(viewerUserId, false, Set.of());
    }

    /** Money across the whole workspace. */
    public static MoneyVisibility workspace(String viewerUserId) {
        return new MoneyVisibility(viewerUserId, true, Set.of());
    }

    /** Money on the listed (already expanded) projects only. */
    public static MoneyVisibility projects(String viewerUserId, Collection<Integer> expandedClientIds) {
        return new MoneyVisibility(viewerUserId, false, expandedClientIds == null ? Set.of() : Set.copyOf(expandedClientIds));
    }

    /** Client price, revenue, profit, exchange rate of a record of {@code clientId} (null = a task without a project). */
    public boolean clientMoney(Integer clientId) {
        return workspaceWide || (clientId != null && clientIds.contains(clientId));
    }

    /** The editor pay of a task of {@code clientId} assigned to {@code assigneeId}. */
    public boolean wage(Integer clientId, String assigneeId) {
        return clientMoney(clientId) || (viewerUserId != null && Objects.equals(viewerUserId, assigneeId));
    }

    /** Whether any money at all is visible beyond the viewer's own wage. */
    public boolean any() {
        return workspaceWide || !clientIds.isEmpty();
    }
}
