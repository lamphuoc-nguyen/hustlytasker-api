package xyz.hustlytasker.mcp.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.dto.request.CreateMcpTokenRequest;
import xyz.hustlytasker.mcp.dto.response.CreatedMcpTokenResponse;
import xyz.hustlytasker.mcp.dto.response.McpTokenResponse;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.service.McpTokenService;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class McpTokenServiceImpl implements McpTokenService {

    static final String MCP_FEATURE = "MCP";
    static final int MAX_ACTIVE_PER_PROFILE = 5;
    static final int DEFAULT_EXPIRY_DAYS = 90;
    static final Set<Integer> ALLOWED_EXPIRY_DAYS = Set.of(30, 90, 365);
    private static final String TARGET_TYPE = "McpAccessToken";

    private final McpAccessTokenRepository tokenRepository;
    private final ProfileAccessService profileAccessService;
    private final EntitlementsService entitlementsService;
    private final UserRepository userRepository;
    private final AuditPort auditPort;
    private final Clock clock;

    @Override
    @Transactional
    public CreatedMcpTokenResponse create(String userId, String impersonatorId, String profileId, CreateMcpTokenRequest request) {
        if (impersonatorId != null) {
            log.warn("event=IMPERSONATE_ACTION_BLOCKED action=createMcpToken impersonatorId={} targetUserId={} profileId={}",
                    impersonatorId, userId, profileId);
            throw new AppException(ErrorCode.IMPERSONATE_ACTION_BLOCKED);
        }
        // Quyền trước, dữ liệu sau: người ngoài profile không được biết hạn nào hợp lệ.
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.USER);
        entitlementsService.requireFeature(profileId, MCP_FEATURE);
        int days = request.getExpiresInDays() == null ? DEFAULT_EXPIRY_DAYS : request.getExpiresInDays();
        if (!ALLOWED_EXPIRY_DAYS.contains(days)) {
            throw new AppException(ErrorCode.MCP_TOKEN_EXPIRY_INVALID);
        }

        // Đếm dưới khoá: hai lượt tạo song song khi đang có 4 token không cùng lọt.
        tokenRepository.acquireCreateLock("mcp:tokens:" + userId + ":" + profileId);
        LocalDateTime now = LocalDateTime.now(clock);
        if (tokenRepository.countActive(userId, profileId, now) >= MAX_ACTIVE_PER_PROFILE) {
            throw new AppException(ErrorCode.MCP_TOKEN_LIMIT_REACHED);
        }
        User user = userRepository.findById(userId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        String token = McpTokens.generate();
        McpAccessToken saved = tokenRepository.save(McpAccessToken.builder()
                .userId(userId)
                .profileId(profileId)
                .name(request.getName().trim())
                .tokenHash(McpTokens.hash(token))
                .displayHint(McpTokens.displayHint(token))
                .scope(request.getScope())
                .sessionVersion(user.getSessionVersion())
                .createdAt(now)
                .expiresAt(now.plusDays(days))
                .build());
        auditPort.record(null, profileId, userId, "mcp_token.created", TARGET_TYPE, saved.getId());
        return new CreatedMcpTokenResponse(token, toResponse(saved, now, null));
    }

    @Override
    @Transactional(readOnly = true)
    public List<McpTokenResponse> listMine(String userId, String profileId) {
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.USER);
        LocalDateTime now = LocalDateTime.now(clock);
        return tokenRepository.findByUserIdAndProfileIdOrderByCreatedAtDesc(userId, profileId).stream()
                .map(t -> toResponse(t, now, null))
                .toList();
    }

    @Override
    @Transactional
    public void revokeMine(String userId, String profileId, String tokenId) {
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.USER);
        McpAccessToken token = tokenRepository.findByIdAndUserIdAndProfileId(tokenId, userId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.MCP_TOKEN_NOT_FOUND));
        revoke(token, userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<McpTokenResponse> listForProfile(String userId, String profileId) {
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.ADMIN);
        LocalDateTime now = LocalDateTime.now(clock);
        List<McpAccessToken> tokens = tokenRepository.findByProfileIdOrderByCreatedAtDesc(profileId);
        Set<String> ownerIds = tokens.stream().map(McpAccessToken::getUserId).collect(Collectors.toSet());
        Map<String, User> owners = userRepository.findAllById(ownerIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        return tokens.stream().map(t -> toResponse(t, now, owners.get(t.getUserId()))).toList();
    }

    @Override
    @Transactional
    public void revokeInProfile(String userId, String profileId, String tokenId) {
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.ADMIN);
        McpAccessToken token = tokenRepository.findByIdAndProfileId(tokenId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.MCP_TOKEN_NOT_FOUND));
        revoke(token, userId);
    }

    private void revoke(McpAccessToken token, String actorUserId) {
        int changed = tokenRepository.revoke(token.getId(), actorUserId, LocalDateTime.now(clock));
        if (changed == 1) {
            auditPort.record(null, token.getProfileId(), actorUserId, "mcp_token.revoked", TARGET_TYPE, token.getId());
        }
    }

    private static McpTokenResponse toResponse(McpAccessToken t, LocalDateTime now, User owner) {
        String status = t.getRevokedAt() != null ? "REVOKED" : (t.getExpiresAt().isAfter(now) ? "ACTIVE" : "EXPIRED");
        return new McpTokenResponse(t.getId(), t.getName(), t.getDisplayHint(), t.getScope(), status,
                t.getCreatedAt(), t.getExpiresAt(), t.getLastUsedAt(), t.getRevokedAt(),
                owner == null ? null : owner.getId(), owner == null ? null : owner.getUsername());
    }
}
