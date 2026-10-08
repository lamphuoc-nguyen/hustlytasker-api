package xyz.hustlytasker.mcp.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.mcp.dto.request.CreateMcpTokenRequest;
import xyz.hustlytasker.mcp.dto.response.CreatedMcpTokenResponse;
import xyz.hustlytasker.mcp.dto.response.McpTokenResponse;
import xyz.hustlytasker.mcp.service.McpTokenService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/profiles/{profileId}/mcp-tokens")
@RequiredArgsConstructor
@Tag(name = "MCP token API", description = "BG7 — token cá nhân để AI (Claude Code, Cursor, claude.ai…) nối vào máy chủ MCP")
public class McpTokenController {

    private final McpTokenService mcpTokenService;

    @GetMapping
    @Operation(summary = "BG7 B5: token MCP của tôi trong profile này (không bao giờ có plaintext/hash)")
    public ResponseEntity<ApiResponse<List<McpTokenResponse>>> listMine(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(mcpTokenService.listMine(userId, profileId)));
    }

    @PostMapping
    @Operation(summary = "BG7 B5: tạo token MCP — scope bắt buộc, hạn 30/90/365 ngày (mặc định 90); token chỉ trả MỘT lần")
    public ResponseEntity<ApiResponse<CreatedMcpTokenResponse>> create(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @AuthenticationPrincipal(expression = "impersonatorId") String impersonatorId,
            @Valid @RequestBody CreateMcpTokenRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(mcpTokenService.create(userId, impersonatorId, profileId, request)));
    }

    @DeleteMapping("/{tokenId}")
    @Operation(summary = "BG7 B5: thu hồi token MCP của tôi (gọi lại lần hai không đổi gì)")
    public ResponseEntity<ApiResponse<Void>> revokeMine(
            @PathVariable String profileId,
            @PathVariable String tokenId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        mcpTokenService.revokeMine(userId, profileId, tokenId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/all")
    @Operation(summary = "BG7 B5: mọi token MCP trong profile, kèm người sở hữu — chỉ OWNER/ADMIN của profile")
    public ResponseEntity<ApiResponse<List<McpTokenResponse>>> listForProfile(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(mcpTokenService.listForProfile(userId, profileId)));
    }

    @DeleteMapping("/all/{tokenId}")
    @Operation(summary = "BG7 B5: OWNER/ADMIN của profile thu hồi bất kỳ token MCP nào trong profile")
    public ResponseEntity<ApiResponse<Void>> revokeInProfile(
            @PathVariable String profileId,
            @PathVariable String tokenId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        mcpTokenService.revokeInProfile(userId, profileId, tokenId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
