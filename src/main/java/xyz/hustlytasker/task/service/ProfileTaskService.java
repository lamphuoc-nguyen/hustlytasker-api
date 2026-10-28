package xyz.hustlytasker.task.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.tenant.service.WorkspaceService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Global is a merge of independently authorized month lists, never a profile-wide permission grant. A bounded
 * cursor per month keeps memory independent of the requested offset and reads beyond the first page when needed.
 * All item enrichment and money masking remains inside the existing workspace TaskService. Ties use immutable ids.
 */
@Service
@RequiredArgsConstructor
public class ProfileTaskService {
    private static final int CHUNK_SIZE = 100;
    private final WorkspaceService workspaceService;
    private final TaskService taskService;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<TaskListItemResponse> getTasks(String callerId, String profileId, String status, String assigneeId,
            Integer clientId, TaskListFilter filter, Pageable requested) {
        // listMyWorkspaces rechecks ProfileAccess, profile state and each active membership on every request.
        var folders = workspaceService.listMyWorkspaces(callerId, profileId);
        Sort sort = validatedSort(requested.getSort());
        Pageable page = PageRequest.of(requested.getPageNumber(), requested.getPageSize(), sort);
        Comparator<TaskListItemResponse> order = comparator(sort);
        PriorityQueue<Cursor> queue = new PriorityQueue<>((a, b) -> order.compare(a.current(), b.current()));
        long total = 0;
        for (var folder : folders) {
            Cursor cursor = new Cursor(callerId, folder.getId(), status, assigneeId, clientId, filter, sort);
            total += cursor.total;
            if (cursor.hasCurrent()) queue.add(cursor);
        }
        List<TaskListItemResponse> result = new ArrayList<>();
        long position = 0;
        long until = page.getOffset() + page.getPageSize();
        while (!queue.isEmpty() && position < until) {
            Cursor cursor = queue.remove();
            if (position >= page.getOffset()) result.add(cursor.current());
            position++;
            // No need to issue another request once the output page is complete.
            if (position < until && cursor.advance()) queue.add(cursor);
        }
        return new PageImpl<>(result, page, total);
    }

    private static Sort validatedSort(Sort requested) {
        Sort sort = requested.isSorted() ? requested : Sort.by(Sort.Direction.DESC, "createdAt");
        List<Sort.Order> orders = new ArrayList<>();
        for (Sort.Order order : sort) {
            // These keys have the same ordering in PostgreSQL and Java. Money and arbitrary expression sorts
            // would reveal masked values or produce incorrectly merged pages; textual display sorting stays in UI.
            if (!List.of("createdAt", "updatedAt", "deadline", "id").contains(order.getProperty())) {
                throw new AppException(ErrorCode.BAD_REQUEST, "Global sort supports createdAt, updatedAt, deadline or id");
            }
            orders.add(new Sort.Order(order.getDirection(), order.getProperty()));
        }
        if (orders.stream().noneMatch(o -> o.getProperty().equals("id"))) orders.add(Sort.Order.asc("id"));
        return Sort.by(orders);
    }

    private static Comparator<TaskListItemResponse> comparator(Sort sort) {
        Comparator<TaskListItemResponse> result = (a, b) -> 0;
        for (Sort.Order order : sort) {
            Comparator<TaskListItemResponse> next = switch (order.getProperty()) {
                case "createdAt" -> Comparator.comparing(TaskListItemResponse::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()));
                case "updatedAt" -> Comparator.comparing(TaskListItemResponse::getUpdatedAt, Comparator.nullsLast(Comparator.naturalOrder()));
                case "deadline" -> Comparator.comparing(TaskListItemResponse::getDeadline, Comparator.nullsLast(Comparator.naturalOrder()));
                default -> Comparator.comparing(TaskListItemResponse::getId);
            };
            // PostgreSQL native ordering: ASC NULLS LAST, DESC NULLS FIRST.
            result = result.thenComparing(order.isDescending() ? next.reversed() : next);
        }
        return result;
    }

    private final class Cursor {
        private final String callerId, workspaceId, status, assigneeId;
        private final Integer clientId;
        private final TaskListFilter filter;
        private final Sort sort;
        private Page<TaskListItemResponse> batch;
        private int pageNumber;
        private int index;
        private final long total;

        private Cursor(String callerId, String workspaceId, String status, String assigneeId,
                Integer clientId, TaskListFilter filter, Sort sort) {
            this.callerId = callerId; this.workspaceId = workspaceId; this.status = status;
            this.assigneeId = assigneeId; this.clientId = clientId; this.filter = filter; this.sort = sort;
            fetch();
            total = batch.getTotalElements();
        }

        private void fetch() {
            batch = taskService.getTasks(callerId, workspaceId, status, assigneeId, clientId, filter,
                    PageRequest.of(pageNumber, CHUNK_SIZE, sort));
            index = 0;
        }

        private boolean hasCurrent() { return index < batch.getNumberOfElements(); }
        private TaskListItemResponse current() { return batch.getContent().get(index); }
        private boolean advance() {
            index++;
            if (!hasCurrent() && batch.hasNext()) { pageNumber++; fetch(); }
            return hasCurrent();
        }
    }
}
