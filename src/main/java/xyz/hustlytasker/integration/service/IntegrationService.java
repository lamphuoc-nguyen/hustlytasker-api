package xyz.hustlytasker.integration.service;

import xyz.hustlytasker.integration.dto.response.ConnectResponse;
import xyz.hustlytasker.integration.dto.response.IntegrationResponse;
import xyz.hustlytasker.integration.dto.response.OAuthCallbackResult;

import java.util.List;
import java.util.Optional;

public interface IntegrationService {
    List<IntegrationResponse> getIntegrations(String workspaceId, String userId);
    void deleteIntegration(String workspaceId, String userId, String provider);
    void revokeIntegrationToken(String workspaceId, String userId, String provider);

    /** Chỉ {@code provider = "google"} được hỗ trợ ở lượt này — xem `PROMPT_P_REMAINING.md` MỤC 3. */
    ConnectResponse beginConnect(String workspaceId, String userId, String provider);

    /**
     * Đường TĨNH {@code GET /api/v1/integrations/google/callback} gọi vào đây — {@code state} mang
     * {@code workspaceId}, không có path variable nào để đọc.
     */
    OAuthCallbackResult handleGoogleCallback(String code, String state, String errorParam, String authenticatedUserId);

    /**
     * Đọc access token đã giải mã cho {@code (workspaceId, userId, provider)}, làm mới TRƯỚC nếu
     * đã hết hạn và còn {@code refreshToken}. Rỗng ⇒ chưa nối tích hợp, người gọi coi như link công
     * khai (hành vi có từ trước — xem `ScanFolderServiceImpl`).
     */
    Optional<String> getValidAccessToken(String workspaceId, String userId, String provider);
}
