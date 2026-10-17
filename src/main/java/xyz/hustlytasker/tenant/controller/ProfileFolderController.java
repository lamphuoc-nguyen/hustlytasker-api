package xyz.hustlytasker.tenant.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.tenant.dto.response.MyWorkspaceResponse;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import java.util.List;

/** Month folders retain their storage id and membership; Profile membership alone never grants folder access. */
@RestController
@RequiredArgsConstructor
public class ProfileFolderController {
    private final WorkspaceService workspaceService;

    @GetMapping("/api/v1/profiles/{profileId}/folders")
    public ApiResponse<List<MyWorkspaceResponse>> folders(@PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ApiResponse.success(workspaceService.listMyWorkspaces(userId, profileId));
    }
}
