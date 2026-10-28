package xyz.hustlytasker.task.service;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.tenant.dto.response.MyWorkspaceResponse;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProfileTaskServiceTest {
    @Test
    void mergesBeyondEachFirstHundredAndCountsAllRowsWithoutReturningOtherContexts() {
        var workspaces = mock(WorkspaceService.class);
        var tasks = mock(TaskService.class);
        when(workspaces.listMyWorkspaces("caller", "profile")).thenReturn(List.of(
                MyWorkspaceResponse.builder().id("august").build(), MyWorkspaceResponse.builder().id("september").build()));
        when(tasks.getTasks(eq("caller"), anyString(), isNull(), isNull(), isNull(), eq(TaskListFilter.NONE), any()))
                .thenAnswer(inv -> {
                    String ws = inv.getArgument(1); Pageable p = inv.getArgument(6);
                    List<TaskListItemResponse> all = new ArrayList<>();
                    for (int i = 0; i < 180; i++) {
                        int n = i * 2 + (ws.equals("august") ? 0 : 1);
                        all.add(TaskListItemResponse.builder().id(String.format("%04d", n)).workspaceId(ws)
                                .createdAt(LocalDateTime.of(2026, 1, 1, 0, 0).plusSeconds(n)).build());
                    }
                    int from = (int) Math.min(p.getOffset(), all.size());
                    return new PageImpl<>(all.subList(from, Math.min(from + p.getPageSize(), all.size())), p, all.size());
                });
        var service = new ProfileTaskService(workspaces, tasks);
        var page = service.getTasks("caller", "profile", null, null, null, TaskListFilter.NONE,
                PageRequest.of(5, 45, Sort.by("createdAt")));
        assertEquals(360, page.getTotalElements());
        assertEquals(45, page.getNumberOfElements());
        assertEquals("0225", page.getContent().getFirst().getId());
        assertEquals("0269", page.getContent().getLast().getId());
        verify(tasks, times(2)).getTasks(eq("caller"), eq("august"), isNull(), isNull(), isNull(), any(), any());
        verify(tasks, times(2)).getTasks(eq("caller"), eq("september"), isNull(), isNull(), isNull(), any(), any());
    }

    @Test
    void rejectsMoneySortInsteadOfExposingHiddenPricesThroughOrder() {
        var workspaces = mock(WorkspaceService.class);
        var tasks = mock(TaskService.class);
        when(workspaces.listMyWorkspaces("caller", "profile")).thenReturn(List.of());
        assertThrows(AppException.class, () -> new ProfileTaskService(workspaces, tasks).getTasks(
                "caller", "profile", null, null, null, TaskListFilter.NONE, PageRequest.of(0, 20, Sort.by("clientPrice"))));
        verifyNoInteractions(tasks);
    }
}
