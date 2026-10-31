package xyz.hustlytasker.task.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.tenant.dto.response.MyWorkspaceResponse;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Global is a list over the caller's own folders, never a profile-wide permission grant: the folders and the caller's role in each
 * are read on every request, and the one query behind it (TaskRepository.findForGlobalList) reads only those. Every row is built
 * inside TaskService, as its source folder builds it, so money masking stays there. Ties use immutable ids.
 */
@Service
@RequiredArgsConstructor
public class ProfileTaskService {
    private final WorkspaceService workspaceService;
    private final TaskService taskService;

    @Transactional(readOnly = true)
    public Page<TaskListItemResponse> getTasks(String callerId, String profileId, ProfileTaskQuery query, Pageable requested) {
        // listMyWorkspaces rechecks ProfileAccess, profile state and each active membership on every request.
        Map<String, WorkspaceRole> roleByFolder = workspaceService.listMyWorkspaces(callerId, profileId).stream()
                .collect(Collectors.toMap(MyWorkspaceResponse::getId, MyWorkspaceResponse::getMyRole));
        Pageable page = PageRequest.of(requested.getPageNumber(), requested.getPageSize(), validatedSort(requested.getSort()));
        return taskService.getProfileTasks(callerId, profileId, roleByFolder, query, page);
    }

    private static Sort validatedSort(Sort requested) {
        Sort sort = requested.isSorted() ? requested : Sort.by(Sort.Direction.DESC, "createdAt");
        List<Sort.Order> orders = new ArrayList<>();
        for (Sort.Order order : sort) {
            // Money and arbitrary expression sorts would reveal masked values through the order.
            if (!List.of("createdAt", "updatedAt", "deadline", "id").contains(order.getProperty())) {
                throw new AppException(ErrorCode.BAD_REQUEST, "Global sort supports createdAt, updatedAt, deadline or id");
            }
            orders.add(new Sort.Order(order.getDirection(), order.getProperty()));
        }
        if (orders.stream().noneMatch(o -> o.getProperty().equals("id"))) orders.add(Sort.Order.asc("id"));
        return Sort.by(orders);
    }
}
