package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.response.StorageBreakdownResponse;
import xyz.hustlytasker.review.dto.response.StorageFileSearchResponse;
import xyz.hustlytasker.review.service.StorageOverviewService;

import java.time.LocalDateTime;

@RestController
@RequiredArgsConstructor
@Tag(name = "Storage API", description = "Velox Storage — dung lượng theo danh mục + tìm file theo bộ lọc")
public class StorageOverviewController {

    private final StorageOverviewService storageOverviewService;

    @GetMapping("/api/v1/review/storage")
    @Operation(summary = "Dung lượng của agency (mọi workspace) theo danh mục: deliverable, raw, bản cũ, ảnh comment, HQ, "
            + "thùng rác (ADMIN+ của workspace; đọc được cả khi gói bị khoá)")
    public ResponseEntity<ApiResponse<StorageBreakdownResponse>> breakdown(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam String workspaceId) {
        return ResponseEntity.ok(ApiResponse.success(storageOverviewService.breakdown(userId, workspaceId)));
    }

    @GetMapping("/api/v1/review/storage/files")
    @Operation(summary = "Tìm file còn sống của workspace theo bộ lọc (q, category DELIVERABLE|RAW_SOURCE, clientId, "
            + "mediaKind, minBytes, since); sort size|updated|name; tối đa 200, truncated khi còn nữa")
    public ResponseEntity<ApiResponse<StorageFileSearchResponse>> search(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam String workspaceId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String clientId,
            @RequestParam(required = false) String mediaKind,
            @RequestParam(required = false) Long minBytes,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime since,
            @RequestParam(required = false, defaultValue = "size") String sort,
            @RequestParam(required = false, defaultValue = "100") int limit) {
        return ResponseEntity.ok(ApiResponse.success(storageOverviewService.search(
                userId, workspaceId, q, category, clientId, mediaKind, minBytes, since, sort, limit)));
    }
}
