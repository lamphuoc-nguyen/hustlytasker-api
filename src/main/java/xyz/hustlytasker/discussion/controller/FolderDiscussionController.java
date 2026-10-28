package xyz.hustlytasker.discussion.controller;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.format.annotation.DateTimeFormat;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.discussion.dto.DiscussionDtos;
import xyz.hustlytasker.discussion.service.impl.FolderDiscussionService;
import java.time.LocalDateTime;
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/workspaces/{ws}/project-folders/{folderId}/discussion")
public class FolderDiscussionController {
    private final FolderDiscussionService service;
    @GetMapping public ApiResponse<DiscussionDtos.Thread> thread(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId,
        @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime before,
        @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime after) {return ApiResponse.success(service.thread(user,ws,folderId,before,after));}
    @PostMapping("/messages") public ApiResponse<DiscussionDtos.Message> post(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId,@Valid @RequestBody DiscussionDtos.PostMessageRequest request) {return ApiResponse.success(service.post(user,ws,folderId,request));}
    @DeleteMapping("/messages/{messageId}") public ApiResponse<Void> delete(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId,@PathVariable String messageId) {service.delete(user,ws,folderId,messageId);return ApiResponse.success(null);}
    @PostMapping("/read") public ApiResponse<Void> read(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId) {service.markRead(user,ws,folderId);return ApiResponse.success(null);}
    @GetMapping("/unread") public ApiResponse<DiscussionDtos.Unread> unread(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId) {return ApiResponse.success(service.unread(user,ws,folderId));}
}
