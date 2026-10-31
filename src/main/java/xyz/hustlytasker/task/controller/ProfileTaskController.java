package xyz.hustlytasker.task.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.service.ProfileTaskQuery;
import xyz.hustlytasker.task.service.ProfileTaskService;
import xyz.hustlytasker.task.service.TaskListFilter;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequiredArgsConstructor
public class ProfileTaskController {
    private final ProfileTaskService service;

    @GetMapping("/api/v1/profiles/{profileId}/tasks")
    public ApiResponse<Page<TaskListItemResponse>> tasks(@PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String assigneeId,
            @RequestParam(required = false) Integer clientId,
            @RequestParam(required = false) List<String> assigneeIds,
            @RequestParam(required = false) List<TaskKind> kinds,
            @RequestParam(required = false) String periodId,
            @RequestParam(required = false) String projectFolderId,
            @RequestParam(required = false) Boolean finished,
            @RequestParam(required = false) String q, Pageable pageable) {
        Set<String> people = assigneeIds == null ? Set.of() : assigneeIds.stream()
                .filter(id -> id != null && !id.isBlank() && !"UNASSIGNED".equals(id)).collect(Collectors.toSet());
        boolean unassigned = assigneeIds != null && assigneeIds.contains("UNASSIGNED");
        boolean withoutPeriod = periodId != null && "none".equalsIgnoreCase(periodId.trim());
        var filter = new TaskListFilter(people, unassigned, kinds == null ? null : Set.copyOf(kinds))
                .withPeriod(withoutPeriod ? null : periodId, withoutPeriod).withProjectFolder(projectFolderId);
        return ApiResponse.success(service.getTasks(userId, profileId,
                new ProfileTaskQuery(status, assigneeId, clientId, filter, finished, q), pageable));
    }
}
