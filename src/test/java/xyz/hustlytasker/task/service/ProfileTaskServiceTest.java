package xyz.hustlytasker.task.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.tenant.dto.response.MyWorkspaceResponse;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProfileTaskServiceTest {
    private static final ProfileTaskQuery QUERY = new ProfileTaskQuery(null, null, null, TaskListFilter.NONE, null, null);

    @Test
    void asksForTheCallersOwnFoldersWithTheirRoleInEach() {
        var workspaces = mock(WorkspaceService.class);
        var tasks = mock(TaskService.class);
        when(workspaces.listMyWorkspaces("caller", "profile")).thenReturn(List.of(
                MyWorkspaceResponse.builder().id("august").myRole(WorkspaceRole.ADMIN).build(),
                MyWorkspaceResponse.builder().id("september").myRole(WorkspaceRole.MEMBER).build()));
        when(tasks.getProfileTasks(any(), any(), any(), any(), any())).thenReturn(Page.empty());

        new ProfileTaskService(workspaces, tasks).getTasks("caller", "profile", QUERY, PageRequest.of(5, 45, Sort.by("createdAt")));

        verify(tasks).getProfileTasks(eq("caller"), eq("profile"),
                eq(Map.of("august", WorkspaceRole.ADMIN, "september", WorkspaceRole.MEMBER)), same(QUERY), any());
    }

    @Test
    void sortsNewestFirstByDefaultAndAlwaysEndsOnTheImmutableId() {
        var workspaces = mock(WorkspaceService.class);
        var tasks = mock(TaskService.class);
        when(workspaces.listMyWorkspaces("caller", "profile")).thenReturn(List.of());
        when(tasks.getProfileTasks(any(), any(), any(), any(), any())).thenReturn(Page.empty());

        new ProfileTaskService(workspaces, tasks).getTasks("caller", "profile", QUERY, PageRequest.of(2, 50));

        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(tasks).getProfileTasks(any(), any(), any(), any(), page.capture());
        assertEquals(PageRequest.of(2, 50, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"))), page.getValue());
    }

    @Test
    void rejectsMoneySortInsteadOfExposingHiddenPricesThroughOrder() {
        var workspaces = mock(WorkspaceService.class);
        var tasks = mock(TaskService.class);
        when(workspaces.listMyWorkspaces("caller", "profile")).thenReturn(List.of());
        assertThrows(AppException.class, () -> new ProfileTaskService(workspaces, tasks).getTasks(
                "caller", "profile", QUERY, PageRequest.of(0, 20, Sort.by("clientPrice"))));
        verifyNoInteractions(tasks);
    }
}
