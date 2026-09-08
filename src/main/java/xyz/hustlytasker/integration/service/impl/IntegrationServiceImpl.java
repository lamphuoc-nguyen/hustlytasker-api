package xyz.hustlytasker.integration.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.integration.dto.response.ConnectResponse;
import xyz.hustlytasker.integration.dto.response.IntegrationResponse;
import xyz.hustlytasker.integration.dto.response.OAuthCallbackResult;
import xyz.hustlytasker.integration.entity.IntegrationToken;
import xyz.hustlytasker.integration.oauth.GoogleOAuthClient;
import xyz.hustlytasker.integration.oauth.OAuthStateSigner;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.service.IntegrationService;
import xyz.hustlytasker.integration.service.TokenEncryptionService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationServiceImpl implements IntegrationService {

    private static final String GOOGLE = "google";

    private final IntegrationTokenRepository integrationTokenRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final TokenEncryptionService tokenEncryptionService;
    private final OAuthStateSigner stateSigner;
    private final GoogleOAuthClient googleOAuthClient;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public List<IntegrationResponse> getIntegrations(String workspaceId, String userId) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        List<IntegrationToken> tokens = integrationTokenRepository.findByWorkspaceIdAndUserId(workspaceId, userId);
        return tokens.stream().map(IntegrationResponse::fromEntity).collect(Collectors.toList());
    }

    @Override
    @Transactional
    public void deleteIntegration(String workspaceId, String userId, String provider) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);

        // Revoke at provider before deleting locally
        revokeIntegrationToken(workspaceId, userId, provider);

        integrationTokenRepository.deleteByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider);
    }

    /**
     * ✅ Thu hồi phía provider nay là một lệnh gọi THẬT cho {@code provider = "google"} — trước
     * lượt này thân hàm là một dòng {@code log.info} (xem `HISTORY_CODE_REVIEWS.md` §18.14, `P-R16`).
     *
     * <p>Cố ý KHÔNG ném khi Google từ chối/lỗi mạng ở revoke: {@code deleteIntegration} vẫn phải làm
     * đúng phần việc của nó — gỡ liên kết cục bộ — dù revoke phía provider có thành công hay không.
     * {@link GoogleOAuthClient#revoke} đã tự nuốt lỗi và chỉ log; ở đây chỉ còn phần giải mã.
     *
     * <p>⚠️ Hàng cũ (nếu có) mã hoá bằng AES/ECB sẽ ném khi giải mã bằng code GCM hiện tại — bắt
     * riêng, log cảnh báo, KHÔNG chặn việc xoá hàng DB vì một hàng legacy hỏng không giải mã được.
     */
    @Override
    public void revokeIntegrationToken(String workspaceId, String userId, String provider) {
        IntegrationToken token = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider)
                .orElse(null);

        if (token == null) {
            return;
        }

        if (!GOOGLE.equals(provider)) {
            log.info("P2: provider={} chưa có lệnh revoke thật, chỉ gỡ liên kết cục bộ", provider);
            return;
        }

        try {
            // Ưu tiên refreshToken: thu hồi nó kéo theo mọi access token đã cấp từ nó phía Google.
            String toRevoke = token.getRefreshToken() != null ? token.getRefreshToken() : token.getAccessToken();
            String decrypted = tokenEncryptionService.decryptToken(toRevoke);
            googleOAuthClient.revoke(decrypted);
        } catch (IllegalStateException e) {
            log.warn("P2: hàng IntegrationToken id={} không giải mã được (có thể mã hoá bằng ECB cũ) — "
                    + "vẫn cho xoá hàng DB, chỉ bỏ qua bước revoke phía Google", token.getId());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ConnectResponse beginConnect(String workspaceId, String userId, String provider) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        if (!GOOGLE.equals(provider)) {
            // Dropbox/Frame.io: lượt sau (PROMPT_P_REMAINING.md MỤC 3 — pilot Google Drive trước).
            throw new AppException(ErrorCode.INTEGRATION_PROVIDER_UNSUPPORTED);
        }
        String state = stateSigner.sign(workspaceId, userId);
        return new ConnectResponse(googleOAuthClient.buildAuthorizationUrl(state));
    }

    /**
     * ⚠️ Thứ tự BẮT BUỘC, đừng đảo: (1) state trước bất kỳ việc gì khác — state hỏng thì dừng ngay,
     * không lộ thêm thông tin; (2) {@code verifyAccess} bằng userId của PHIÊN HIỆN TẠI (cookie), KHÔNG
     * tin userId trong state — hai lớp cùng đóng CSRF/state-fixation, thiếu một lớp là không đủ;
     * (3) đổi code; (4) mã hoá + upsert. Xem `PROMPT_P_REMAINING.md` MỤC 3 Giai đoạn E.
     */
    @Override
    @Transactional
    public OAuthCallbackResult handleGoogleCallback(String code, String state, String errorParam, String authenticatedUserId) {
        if (errorParam != null) {
            // Người dùng bấm "Cancel" ở màn hình đồng ý của Google — kết quả BÌNH THƯỜNG của luồng
            // OAuth, không phải sự cố. Không đổi code (không có code để đổi).
            log.info("P2: người dùng huỷ kết nối Google (error={})", errorParam);
            return OAuthCallbackResult.cancelled(GOOGLE);
        }

        Optional<OAuthStateSigner.Claims> claims = stateSigner.verify(state);
        if (claims.isEmpty()) {
            return OAuthCallbackResult.error(GOOGLE);
        }
        String workspaceId = claims.get().workspaceId();
        String stateUserId = claims.get().userId();

        // State phải khớp CẢ workspaceId LẪN userId của phiên đã bắt đầu connect — không chỉ chữ ký
        // hợp lệ. Người dùng B đăng nhập rồi mở lại một state cũ của người dùng A (chữ ký vẫn đúng,
        // vì A ký hợp lệ) không được phép hoàn tất kết nối vào tài khoản của A.
        if (!stateUserId.equals(authenticatedUserId)) {
            log.warn("P2: state hợp lệ nhưng userId không khớp phiên hiện tại — từ chối");
            return OAuthCallbackResult.error(GOOGLE);
        }
        workspaceAccessService.verifyAccess(authenticatedUserId, workspaceId, WorkspaceRole.MEMBER);

        GoogleOAuthClient.TokenResult tokenResult;
        try {
            tokenResult = googleOAuthClient.exchangeCode(code);
        } catch (AppException e) {
            return OAuthCallbackResult.error(GOOGLE);
        }

        upsertToken(workspaceId, authenticatedUserId, tokenResult);
        return OAuthCallbackResult.connected(GOOGLE);
    }

    /**
     * Tra theo UNIQUE có sẵn {@code (userId, workspaceId, provider)}
     * ({@code V1__baseline.sql:2811}) rồi sửa tại chỗ nếu có — KHÔNG luôn INSERT. Cùng bài học
     * `upsertScheduleRule` của P1 (`HISTORY_CODE_REVIEWS.md` §18.4): "kết nối lại" một provider đã
     * nối trước đó phải THAY token cũ, không đẻ thêm dòng rồi đâm UNIQUE.
     */
    private void upsertToken(String workspaceId, String userId, GoogleOAuthClient.TokenResult tokenResult) {
        IntegrationToken token = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, GOOGLE)
                // KHÔNG set `id` thủ công: entity đã khai `@GeneratedValue(strategy = GenerationType.UUID)`.
                .orElseGet(() -> IntegrationToken.builder()
                        .workspaceId(workspaceId)
                        .userId(userId)
                        .provider(GOOGLE)
                        .build());

        token.setAccessToken(tokenEncryptionService.encryptToken(tokenResult.accessToken()));
        if (tokenResult.refreshToken() != null) {
            token.setRefreshToken(tokenEncryptionService.encryptToken(tokenResult.refreshToken()));
        }
        token.setExpiresAt(tokenResult.expiresAt());
        token.setAccountEmail(tokenResult.accountEmail());
        integrationTokenRepository.save(token);
        log.info("P2: nối Google Drive thành công cho workspace={} user={}", workspaceId, userId);
    }

    @Override
    @Transactional
    public Optional<String> getValidAccessToken(String workspaceId, String userId, String provider) {
        Optional<IntegrationToken> maybeToken = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider);
        if (maybeToken.isEmpty()) {
            return Optional.empty();
        }
        IntegrationToken token = maybeToken.get();

        boolean expired = token.getExpiresAt() != null && token.getExpiresAt().isBefore(LocalDateTime.now(clock));
        if (!expired) {
            return Optional.of(tokenEncryptionService.decryptToken(token.getAccessToken()));
        }

        if (token.getRefreshToken() == null || !GOOGLE.equals(provider)) {
            throw new AppException(ErrorCode.INTEGRATION_TOKEN_EXPIRED_NO_REFRESH);
        }

        String decryptedRefresh = tokenEncryptionService.decryptToken(token.getRefreshToken());
        GoogleOAuthClient.TokenResult refreshed = googleOAuthClient.refresh(decryptedRefresh);

        token.setAccessToken(tokenEncryptionService.encryptToken(refreshed.accessToken()));
        token.setRefreshToken(tokenEncryptionService.encryptToken(refreshed.refreshToken()));
        token.setExpiresAt(refreshed.expiresAt());
        integrationTokenRepository.save(token);

        return Optional.of(refreshed.accessToken());
    }
}
