package xyz.hustlytasker.discussion.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.discussion.dto.DiscussionDtos;
import xyz.hustlytasker.discussion.service.DiscussionService;

import java.time.LocalDateTime;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/profiles/{profileId}/projects/{projectId}/discussion")
@Tag(name = "Project discussion API", description = "VX-D29 — the dock: a project's team channel (team only)")
public class ProjectDiscussionController {

    private final DiscussionService discussionService;

    /** The dock's routes name a project; the channel is that project's team channel. */
    private static String channel(Integer projectId) {
        return "project:" + projectId;
    }

    @GetMapping
    @Operation(summary = "The thread: newest page, the page before `before`, or what arrived since `after` (polling)")
    public ResponseEntity<ApiResponse<DiscussionDtos.Thread>> thread(
            @PathVariable String profileId,
            @PathVariable Integer projectId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime before,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime after,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.thread(userId, profileId, channel(projectId), before, after)));
    }

    @PostMapping("/messages")
    @Operation(summary = "Post a message; @mentioned teammates are notified")
    public ResponseEntity<ApiResponse<DiscussionDtos.Message>> post(
            @PathVariable String profileId,
            @PathVariable Integer projectId,
            @Valid @RequestBody DiscussionDtos.PostMessageRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.post(userId, profileId, channel(projectId), request)));
    }

    @DeleteMapping("/messages/{messageId}")
    @Operation(summary = "Delete your own message")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable String profileId,
            @PathVariable Integer projectId,
            @PathVariable String messageId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        discussionService.delete(userId, profileId, channel(projectId), messageId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/read")
    @Operation(summary = "Mark the thread read up to now")
    public ResponseEntity<ApiResponse<Void>> markRead(
            @PathVariable String profileId,
            @PathVariable Integer projectId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        discussionService.markRead(userId, profileId, channel(projectId));
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/unread")
    @Operation(summary = "Messages by others since you last read")
    public ResponseEntity<ApiResponse<DiscussionDtos.Unread>> unread(
            @PathVariable String profileId,
            @PathVariable Integer projectId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.unread(userId, profileId, channel(projectId))));
    }
}
