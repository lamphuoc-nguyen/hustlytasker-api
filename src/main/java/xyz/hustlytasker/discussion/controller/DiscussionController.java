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
import java.util.List;

/**
 * VX-D30 Discussions page. A channel is named in the path by its key: {@code project:12}, {@code client:3},
 * {@code dm:<userId>}.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/profiles/{profileId}/discussions")
@Tag(name = "Discussions API", description = "VX-D30 — channels, direct messages, mentions, activity and search (team only)")
public class DiscussionController {

    private final DiscussionService discussionService;

    @GetMapping("/channels")
    @Operation(summary = "Channels with messages you can see, newest first, with unread counts")
    public ResponseEntity<ApiResponse<List<DiscussionDtos.Channel>>> channels(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.channels(userId, profileId)));
    }

    @GetMapping("/channels/{channelKey}")
    @Operation(summary = "One channel: newest page, the page before `before`, or what arrived since `after` (polling)")
    public ResponseEntity<ApiResponse<DiscussionDtos.Thread>> thread(
            @PathVariable String profileId,
            @PathVariable String channelKey,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime before,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime after,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.thread(userId, profileId, channelKey, before, after)));
    }

    @PostMapping("/channels/{channelKey}/messages")
    @Operation(summary = "Post a message; @mentioned teammates are notified")
    public ResponseEntity<ApiResponse<DiscussionDtos.Message>> post(
            @PathVariable String profileId,
            @PathVariable String channelKey,
            @Valid @RequestBody DiscussionDtos.PostMessageRequest request,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.post(userId, profileId, channelKey, request)));
    }

    @DeleteMapping("/channels/{channelKey}/messages/{messageId}")
    @Operation(summary = "Delete your own message")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable String profileId,
            @PathVariable String channelKey,
            @PathVariable String messageId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        discussionService.delete(userId, profileId, channelKey, messageId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/channels/{channelKey}/read")
    @Operation(summary = "Mark the channel read up to now")
    public ResponseEntity<ApiResponse<Void>> markRead(
            @PathVariable String profileId,
            @PathVariable String channelKey,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        discussionService.markRead(userId, profileId, channelKey);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/mentions")
    @Operation(summary = "Threads: messages that mention you, newest first")
    public ResponseEntity<ApiResponse<DiscussionDtos.Feed>> mentions(
            @PathVariable String profileId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime before,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.mentions(userId, profileId, before)));
    }

    @GetMapping("/activity")
    @Operation(summary = "Activity: the newest messages across channels you can see")
    public ResponseEntity<ApiResponse<DiscussionDtos.Feed>> activity(
            @PathVariable String profileId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime before,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.activity(userId, profileId, before)));
    }

    @GetMapping("/search")
    @Operation(summary = "Messages containing the text (2+ characters) across channels you can see")
    public ResponseEntity<ApiResponse<DiscussionDtos.Feed>> search(
            @PathVariable String profileId,
            @RequestParam String q,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(discussionService.search(userId, profileId, q)));
    }
}
