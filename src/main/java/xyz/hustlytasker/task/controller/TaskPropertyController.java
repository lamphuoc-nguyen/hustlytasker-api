package xyz.hustlytasker.task.controller;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.service.impl.TaskPropertyService;

@RestController
@RequiredArgsConstructor
public class TaskPropertyController {
    private final TaskPropertyService properties;
    @PatchMapping("/api/v1/tasks/{taskId}/properties")
    public ApiResponse<TaskResponse> patch(@AuthenticationPrincipal(expression="id") String caller,
            @PathVariable String taskId, @RequestBody TaskPropertyService.Patch patch) {
        return ApiResponse.success(properties.patch(caller,taskId,patch));
    }
}
