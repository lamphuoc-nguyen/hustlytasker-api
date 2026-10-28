package xyz.hustlytasker.tenant.access;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SPEC.md §2.1.2 intersection algebra, plus the subset order the delegation checks use. */
class ScopeSpecTest {

    private static final ScopeSpec OFF = ScopeSpec.off();
    private static final ScopeSpec ALL = ScopeSpec.workspace();

    private static ScopeSpec projects(Integer... ids) {
        return ScopeSpec.projects(List.of(ids));
    }

    @Test
    void offAbsorbsAndWorkspaceIsNeutral() {
        for (ScopeSpec x : List.of(OFF, ALL, projects(1, 2), ScopeSpec.own("u", null), ScopeSpec.own("u", List.of(3)))) {
            assertEquals(OFF, OFF.intersect(x));
            assertEquals(OFF, x.intersect(OFF));
            assertEquals(x, ALL.intersect(x));
            assertEquals(x, x.intersect(ALL));
        }
    }

    @Test
    void projectsIntersectAsSetsAndAnEmptyResultIsOff() {
        assertEquals(projects(2), projects(1, 2).intersect(projects(2, 3)));
        assertEquals(OFF, projects(1).intersect(projects(2)));
        assertEquals(OFF, ScopeSpec.projects(List.of()));
        assertEquals(OFF, ScopeSpec.projects(null));
    }

    @Test
    void ownWithinProjectsIsOwnBoundedByTheList() {
        ScopeSpec own = ScopeSpec.own("editor", null);
        ScopeSpec result = own.intersect(projects(1, 2));
        assertEquals(AccessMode.OWN, result.mode());
        assertEquals("editor", result.ownUserId());
        assertEquals(Set.of(1, 2), result.clientIds());
        assertEquals(result, projects(1, 2).intersect(own).forViewer("editor"));
        assertEquals(ScopeSpec.own("editor", List.of(2)), ScopeSpec.own("editor", List.of(1, 2)).intersect(projects(2, 3)));
        assertEquals(OFF, ScopeSpec.own("editor", List.of(1)).intersect(projects(2)));
        assertEquals(own, own.intersect(ScopeSpec.own("editor", null)));
        assertEquals(OFF, ScopeSpec.own("x", List.of()));
    }

    @Test
    void withinIsTheSubsetOrderWithOwnAsALevel() {
        assertTrue(OFF.isWithin(OFF));
        assertTrue(OFF.isWithin(projects(1)));
        assertTrue(projects(1).isWithin(ALL));
        assertTrue(ALL.isWithin(ALL));
        assertFalse(ALL.isWithin(projects(1)));
        assertFalse(projects(1).isWithin(OFF));
        assertTrue(projects(1).isWithin(projects(1, 2)));
        assertFalse(projects(1, 3).isWithin(projects(1, 2)));
        // OWN as a level: an editor's own tasks are within "own tasks" whoever's scope that is.
        assertTrue(ScopeSpec.own("editor", null).isWithin(ScopeSpec.own("supervisor", null)));
        assertTrue(ScopeSpec.own("editor", List.of(1)).isWithin(projects(1, 2)));
        assertFalse(ScopeSpec.own("editor", null).isWithin(projects(1)));
        // Other people's tasks of a project are never "own".
        assertFalse(projects(1).isWithin(ScopeSpec.own("supervisor", null)));
    }

    @Test
    void coversClientReadsTheProjectBound() {
        assertTrue(ALL.coversClient(9));
        assertFalse(OFF.coversClient(9));
        assertTrue(projects(1, 9).coversClient(9));
        assertFalse(projects(1).coversClient(9));
        assertFalse(projects(1).coversClient(null));
        assertTrue(ScopeSpec.own("u", null).coversClient(9));
    }

    @Test
    void clientIdsAreImmutableAndOffHasNoList() {
        assertNull(OFF.clientIds());
        assertNull(ALL.clientIds());
        ScopeSpec p = projects(3, 1);
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class, () -> p.clientIds().add(5));
    }

    @Test
    void parsingIsStrictButCaseInsensitive() {
        assertEquals(AccessPermission.VIEW_MONEY, AccessPermission.parse("view_money").orElseThrow());
        assertTrue(AccessPermission.parse("VIEW_ALL").isEmpty());
        assertEquals(AccessMode.PROJECTS, AccessMode.parse("projects").orElseThrow());
        assertTrue(AccessMode.parse(null).isEmpty());
        assertTrue(AccessPermission.VIEW_CALENDAR.allows(AccessMode.OWN));
        assertFalse(AccessPermission.VIEW_MONEY.allows(AccessMode.OWN));
        assertFalse(AccessPermission.EDIT_LINKS.allows(AccessMode.OWN));
        assertTrue(AccessPermission.EDIT_LINKS.allows(AccessMode.PROJECTS));
    }
}
