package xyz.hustlytasker.crm.controller;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.crm.service.impl.FolderCopyService;
import java.util.List;
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/workspaces/{ws}/project-folders")
public class FolderSetupController {
    private final FolderCopyService copies;
    public record EmptyFolders(List<String> folderIds) {}
    @PostMapping("/activate-empty")
    public ApiResponse<Void> activateEmpty(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@RequestBody EmptyFolders request) {
        copies.activateEmpty(user,ws,request.folderIds()); return ApiResponse.success(null);
    }
}
