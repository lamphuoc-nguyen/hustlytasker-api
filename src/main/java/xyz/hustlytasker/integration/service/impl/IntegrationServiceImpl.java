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
import xyz.hustlytasker.integration.oauth.DropboxOAuthClient;
import xyz.hustlytasker.integration.oauth.GoogleOAuthClient;
import xyz.hustlytasker.integration.oauth.OAuthStateSigner;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.service.IntegrationService;
import xyz.hustlytasker.integration.service.TokenEncryptionService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationServiceImpl implements IntegrationService {

    private static final String GOOGLE = "google";
    private static final String DROPBOX = "dropbox";

    private final IntegrationTokenRepository integrationTokenRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final TokenEncryptionService tokenEncryptionService;
    private final OAuthStateSigner stateSigner;
    private final GoogleOAuthClient googleOAuthClient;
    private final DropboxOAuthClient dropboxOAuthClient;
    private final Clock clock;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;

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
     * ✅ Thu hồi phía provider nay là một lệnh gọi THẬT cho {@code google}/{@code dropbox} — trước
     * lượt đầu thân hàm là một dòng {@code log.info} (xem `HISTORY_CODE_REVIEWS.md` §18.14, `P-R16`).
     *
     * <p>Cố ý KHÔNG ném khi provider từ chối/lỗi mạng ở revoke: {@code deleteIntegration} vẫn phải
     * làm đúng phần việc của nó — gỡ liên kết cục bộ — dù revoke phía provider có thành công hay
     * không. Cả hai client đã tự nuốt lỗi và chỉ log; ở đây chỉ còn phần giải mã + chọn token.
     *
     * <p>⚠️ Google ưu tiên {@code refreshToken} (thu hồi nó kéo theo mọi access token đã cấp từ nó).
     * Dropbox thì NGƯỢC LẠI phải dùng {@code accessToken} — API của Dropbox xác thực lệnh gọi revoke
     * BẰNG chính token truyền trong header, không nhận một token khác làm tham số quản trị (xem
     * javadoc {@link DropboxOAuthClient#revoke}); Dropbox tự thu hồi cả refresh token đi kèm.
     *
     * <p>⚠️ Hàng cũ mã hoá bằng AES/ECB sẽ ném khi giải mã bằng code GCM hiện tại — bắt riêng, log
     * cảnh báo, KHÔNG chặn việc xoá hàng DB vì một hàng legacy hỏng không giải mã được.
     */
    @Override
    public void revokeIntegrationToken(String workspaceId, String userId, String provider) {
        IntegrationToken token = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider)
                .orElse(null);

        if (token == null) {
            return;
        }

        if (!GOOGLE.equals(provider) && !DROPBOX.equals(provider)) {
            log.info("P2: provider={} chưa có lệnh revoke thật, chỉ gỡ liên kết cục bộ", provider);
            return;
        }

        try {
            if (GOOGLE.equals(provider)) {
                String toRevoke = token.getRefreshToken() != null ? token.getRefreshToken() : token.getAccessToken();
                googleOAuthClient.revoke(tokenEncryptionService.decryptToken(toRevoke));
            } else {
                dropboxOAuthClient.revoke(tokenEncryptionService.decryptToken(token.getAccessToken()));
            }
        } catch (IllegalStateException e) {
            log.warn("P2: hàng IntegrationToken id={} không giải mã được (có thể mã hoá bằng ECB cũ) — "
                    + "vẫn cho xoá hàng DB, chỉ bỏ qua bước revoke phía provider", token.getId());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ConnectResponse beginConnect(String workspaceId, String userId, String provider) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        // AF A2.3 (OPEN_ITEMS N44 (3)): kết nối cloud là đường GHI (tạo IntegrationToken) — gate ở đây, nơi người dùng bấm;
        // callback OAuth gate lại nhưng trả kết quả lỗi thay vì ném (đó là redirect từ Google/Dropbox, không phải API call).
        assertWriteAllowedFor(workspaceId);
        String state = stateSigner.sign(workspaceId, userId);
        if (GOOGLE.equals(provider)) {
            return new ConnectResponse(googleOAuthClient.buildAuthorizationUrl(state));
        }
        if (DROPBOX.equals(provider)) {
            return new ConnectResponse(dropboxOAuthClient.buildAuthorizationUrl(state));
        }
        // Frame.io: token tĩnh, không đi qua đường authorization-code — xem MỤC connect-token riêng.
        throw new AppException(ErrorCode.INTEGRATION_PROVIDER_UNSUPPORTED);
    }

    @Override
    @Transactional
    public OAuthCallbackResult handleGoogleCallback(String code, String state, String errorParam, String authenticatedUserId) {
        return handleOAuthCallback(GOOGLE, code, state, errorParam, authenticatedUserId, c -> {
            GoogleOAuthClient.TokenResult r = googleOAuthClient.exchangeCode(c);
            return new TokenFields(r.accessToken(), r.refreshToken(), r.expiresAt(), r.accountEmail());
        });
    }

    @Override
    @Transactional
    public OAuthCallbackResult handleDropboxCallback(String code, String state, String errorParam, String authenticatedUserId) {
        return handleOAuthCallback(DROPBOX, code, state, errorParam, authenticatedUserId, c -> {
            DropboxOAuthClient.TokenResult r = dropboxOAuthClient.exchangeCode(c);
            return new TokenFields(r.accessToken(), r.refreshToken(), r.expiresAt(), r.accountEmail());
        });
    }

    /**
     * Vỏ chung cho {@code TokenResult} của TỪNG provider (mỗi provider tự sở hữu record riêng — xem
     * javadoc {@link DropboxOAuthClient}) — chỉ tồn tại trong nội bộ lớp này để {@link #handleOAuthCallback}
     * có một kiểu trả về duy nhất, không phải chọn "provider nào là chuẩn" hay dispatch bằng {@code instanceof}.
     */
    private void assertWriteAllowedFor(String workspaceId) {
        String profileId = workspaceRepository.findById(workspaceId)
                .map(xyz.hustlytasker.tenant.entity.Workspace::getProfileId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        entitlementsService.assertWriteAllowed(profileId);
    }

    private record TokenFields(String accessToken, String refreshToken, LocalDateTime expiresAt, String accountEmail) {}

    /**
     * ⚠️ Thứ tự BẮT BUỘC, đừng đảo: (1) state trước bất kỳ việc gì khác — state hỏng thì dừng ngay,
     * không lộ thêm thông tin; (2) {@code verifyAccess} bằng userId của PHIÊN HIỆN TẠI (cookie), KHÔNG
     * tin userId trong state — hai lớp cùng đóng CSRF/state-fixation, thiếu một lớp là không đủ;
     * (3) đổi code; (4) mã hoá + upsert. Xem `PROMPT_P_REMAINING.md` MỤC 3 Giai đoạn E.
     *
     * <p>Dùng chung cho Google/Dropbox (rút ra khi thêm Dropbox, `PROMPT_P_REMAINING.md` MỤC 3 lượt
     * Dropbox) thay vì chép lại: đây là logic BẢO MẬT (thứ tự state → verifyAccess → exchange), hai
     * bản sao lệch nhau dù chỉ một dòng cũng là một lớp lỗ hổng — tham số duy nhất khác nhau giữa hai
     * provider là hàm đổi code, truyền vào qua {@code exchangeCode}.
     */
    private OAuthCallbackResult handleOAuthCallback(
            String provider, String code, String state, String errorParam, String authenticatedUserId,
            Function<String, TokenFields> exchangeCode
    ) {
        if (errorParam != null) {
            // Người dùng bấm "Cancel" ở màn hình đồng ý — kết quả BÌNH THƯỜNG của luồng OAuth, không
            // phải sự cố. Không đổi code (không có code để đổi).
            log.info("P2: người dùng huỷ kết nối {} (error={})", provider, errorParam);
            return OAuthCallbackResult.cancelled(provider);
        }

        Optional<OAuthStateSigner.Claims> claims = stateSigner.verify(state);
        if (claims.isEmpty()) {
            return OAuthCallbackResult.error(provider);
        }
        String workspaceId = claims.get().workspaceId();
        String stateUserId = claims.get().userId();

        // State phải khớp CẢ workspaceId LẪN userId của phiên đã bắt đầu connect — không chỉ chữ ký
        // hợp lệ. Người dùng B đăng nhập rồi mở lại một state cũ của người dùng A (chữ ký vẫn đúng,
        // vì A ký hợp lệ) không được phép hoàn tất kết nối vào tài khoản của A.
        if (!stateUserId.equals(authenticatedUserId)) {
            log.warn("P2: state {} hợp lệ nhưng userId không khớp phiên hiện tại — từ chối", provider);
            return OAuthCallbackResult.error(provider);
        }
        workspaceAccessService.verifyAccess(authenticatedUserId, workspaceId, WorkspaceRole.MEMBER);
        try {
            assertWriteAllowedFor(workspaceId); // AF A2.3: gói rơi vào GRACE/LOCKED giữa beginConnect và callback
        } catch (AppException e) {
            log.info("P2: từ chối lưu token {} — khoá ghi theo gói ({})", provider, e.getErrorCode());
            return OAuthCallbackResult.error(provider);
        }
        TokenFields fields;
        try {
            fields = exchangeCode.apply(code);
        } catch (AppException e) {
            return OAuthCallbackResult.error(provider);
        }

        upsertToken(workspaceId, authenticatedUserId, provider,
                fields.accessToken(), fields.refreshToken(), fields.expiresAt(), fields.accountEmail());
        return OAuthCallbackResult.connected(provider);
    }

    /**
     * Tra theo UNIQUE có sẵn {@code (userId, workspaceId, provider)}
     * ({@code V1__baseline.sql:2811}) rồi sửa tại chỗ nếu có — KHÔNG luôn INSERT. Cùng bài học
     * `upsertScheduleRule` của P1 (`HISTORY_CODE_REVIEWS.md` §18.4): "kết nối lại" một provider đã
     * nối trước đó phải THAY token cũ, không đẻ thêm dòng rồi đâm UNIQUE.
     *
     * <p>Nhận trực tiếp bốn trường thay vì kiểu {@code TokenResult} của một provider cụ thể — mỗi
     * provider tự sở hữu record {@code TokenResult} của nó (xem javadoc {@link DropboxOAuthClient}),
     * nên một chữ ký chung ở đây tránh phải chọn "provider nào là chuẩn".
     */
    private void upsertToken(String workspaceId, String userId, String provider,
                              String accessToken, String refreshToken, LocalDateTime expiresAt, String accountEmail) {
        IntegrationToken token = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider)
                // KHÔNG set `id` thủ công: entity đã khai `@GeneratedValue(strategy = GenerationType.UUID)`.
                .orElseGet(() -> IntegrationToken.builder()
                        .workspaceId(workspaceId)
                        .userId(userId)
                        .provider(provider)
                        .build());

        token.setAccessToken(tokenEncryptionService.encryptToken(accessToken));
        if (refreshToken != null) {
            token.setRefreshToken(tokenEncryptionService.encryptToken(refreshToken));
        }
        token.setExpiresAt(expiresAt);
        token.setAccountEmail(accountEmail);
        integrationTokenRepository.save(token);
        log.info("P2: nối {} thành công cho workspace={} user={}", provider, workspaceId, userId);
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

        boolean canRefresh = (GOOGLE.equals(provider) || DROPBOX.equals(provider)) && token.getRefreshToken() != null;
        if (!canRefresh) {
            throw new AppException(ErrorCode.INTEGRATION_TOKEN_EXPIRED_NO_REFRESH);
        }

        String decryptedRefresh = tokenEncryptionService.decryptToken(token.getRefreshToken());
        String newAccessToken;
        String newRefreshToken;
        LocalDateTime newExpiresAt;
        if (GOOGLE.equals(provider)) {
            GoogleOAuthClient.TokenResult refreshed = googleOAuthClient.refresh(decryptedRefresh);
            newAccessToken = refreshed.accessToken();
            newRefreshToken = refreshed.refreshToken();
            newExpiresAt = refreshed.expiresAt();
        } else {
            DropboxOAuthClient.TokenResult refreshed = dropboxOAuthClient.refresh(decryptedRefresh);
            newAccessToken = refreshed.accessToken();
            newRefreshToken = refreshed.refreshToken();
            newExpiresAt = refreshed.expiresAt();
        }

        token.setAccessToken(tokenEncryptionService.encryptToken(newAccessToken));
        token.setRefreshToken(tokenEncryptionService.encryptToken(newRefreshToken));
        token.setExpiresAt(newExpiresAt);
        integrationTokenRepository.save(token);

        return Optional.of(newAccessToken);
    }
}
