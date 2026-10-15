package xyz.hustlytasker.task.controller;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.resource.TaskResourceService;
import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/tasks/{taskId}/resources")
public class TaskResourceController {
    private final TaskResourceService resources;
    @GetMapping public ApiResponse<List<TaskResourceService.Item>> list(@AuthenticationPrincipal(expression="id") String caller,@PathVariable String taskId){return ApiResponse.success(resources.list(caller,taskId));}
    @PostMapping public ApiResponse<TaskResourceService.Item> add(@AuthenticationPrincipal(expression="id") String caller,@PathVariable String taskId,@RequestBody TaskResourceService.Input input){return ApiResponse.success(resources.add(caller,taskId,input));}
    @PatchMapping("/{itemId}") public ApiResponse<TaskResourceService.Item> update(@AuthenticationPrincipal(expression="id") String caller,@PathVariable String taskId,@PathVariable String itemId,@RequestBody TaskResourceService.Input input){return ApiResponse.success(resources.update(caller,taskId,itemId,input));}
    @DeleteMapping("/{itemId}") public ApiResponse<Void> delete(@AuthenticationPrincipal(expression="id") String caller,@PathVariable String taskId,@PathVariable String itemId){resources.delete(caller,taskId,itemId);return ApiResponse.success(null);}
    public record Order(String slot,List<String> ids){}
    @PutMapping("/order") public ApiResponse<List<TaskResourceService.Item>> order(@AuthenticationPrincipal(expression="id") String caller,@PathVariable String taskId,@RequestBody Order order){return ApiResponse.success(resources.order(caller,taskId,order.slot(),order.ids()));}
}
