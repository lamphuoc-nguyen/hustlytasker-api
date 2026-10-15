package xyz.hustlytasker.review.resource;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.resource.ResourceFileLookup;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class ResourceFileController {
    private final ResourceFileService files;
    @PostMapping("/api/v1/review/resource-files/initiate")
    public ApiResponse<ResourceFileService.Ticket> initiate(@AuthenticationPrincipal(expression="id") String caller,@RequestHeader("Idempotency-Key") String key,@RequestBody ResourceFileService.Initiate request){return ApiResponse.success(files.initiate(caller,null,request,key));}
    @PostMapping("/api/v1/tasks/{taskId}/resource-files/initiate")
    public ApiResponse<ResourceFileService.Ticket> initiateTask(@AuthenticationPrincipal(expression="id") String caller,@PathVariable String taskId,@RequestHeader("Idempotency-Key") String key,@RequestBody ResourceFileService.Initiate request){return ApiResponse.success(files.initiate(caller,taskId,request,key));}
    @PostMapping("/api/v1/review/resource-files/{id}/complete")
    public ApiResponse<ResourceFileLookup.FileInfo> complete(@AuthenticationPrincipal(expression="id") String caller,@PathVariable String id,@RequestBody(required=false) ResourceFileService.Complete request){return ApiResponse.success(files.complete(caller,id,request));}
    @GetMapping("/api/v1/review/resource-files/{id}/download-url")
    public ApiResponse<Map<String,String>> download(@AuthenticationPrincipal(expression="id") String caller,@PathVariable String id){return ApiResponse.success(Map.of("url",files.download(caller,id)));}
}
