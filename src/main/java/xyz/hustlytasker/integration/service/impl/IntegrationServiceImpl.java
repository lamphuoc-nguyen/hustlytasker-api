package xyz.hustlytasker.integration.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.integration.dto.response.IntegrationResponse;
import xyz.hustlytasker.integration.entity.IntegrationToken;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.service.IntegrationService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationServiceImpl implements IntegrationService {

    private final IntegrationTokenRepository integrationTokenRepository;
    private final WorkspaceAccessService workspaceAccessService;
    // ⚠️ `TokenEncryptionService` CỐ Ý không còn được inject ở đây. Bản cũ giữ nó để giải mã hai
    // token trong `revokeIntegrationToken` rồi không dùng tới — một dependency chết. Nó quay lại
    // cùng lúc với lệnh gọi revoke thật, không sớm hơn.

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
     * ⚠️ <b>Thu hồi phía provider CHƯA ĐƯỢC CÀI ĐẶT</b> — và javadoc này là chỗ duy nhất nói ra
     * điều đó, nên đừng xoá nó khi chưa làm.
     *
     * <p>Ô checklist Giai đoạn B ghi *"gọi cơ chế revoke token qua IntegrationTokensLib"* và đã
     * đánh {@code [x]}; thực tế thân hàm là một dòng {@code log.info}. Bản cũ còn <b>giải mã cả hai
     * token vào biến cục bộ rồi không dùng</b> — vừa là code chết, vừa là một lượt giải mã bí mật
     * không có lý do, thứ chỉ làm tăng bề mặt lộ qua heap dump/log.
     *
     * <p><b>Hệ quả thật, cần biết trước khi dùng:</b> {@code deleteIntegration} xoá hàng ở DB ta,
     * nhưng <b>token vẫn còn sống phía Google/Dropbox/Frame.io</b> cho tới khi hết hạn tự nhiên
     * hoặc người dùng tự gỡ trong trang bảo mật của provider. Đó là mất mát thật về bảo mật khi
     * người dùng bấm "ngắt kết nối" và tin rằng quyền đã bị thu hồi.
     *
     * <p>Chưa ném {@code 1258} ở đây (khác đường quét) vì {@code deleteIntegration} <b>vẫn làm
     * đúng phần việc của mình</b>: gỡ liên kết phía ta. Ném lỗi sẽ chặn cả thao tác đó và để người
     * dùng không gỡ được gì cả — tệ hơn.
     */
    @Override
    public void revokeIntegrationToken(String workspaceId, String userId, String provider) {
        IntegrationToken token = integrationTokenRepository
                .findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider)
                .orElse(null);

        if (token == null) {
            return;
        }

        // KHÔNG giải mã ở đây: chưa có lệnh gọi nào cần plaintext. Giải mã sẽ quay lại cùng lúc với
        // client thật (vd POST https://oauth2.googleapis.com/revoke?token={refreshToken}).
        log.warn("P2: gỡ liên kết provider={} của user={} trong workspace={} — hàng DB đã xoá, "
                        + "NHƯNG token phía provider CHƯA bị thu hồi (chưa cài đặt)",
                provider, userId, workspaceId);
    }
}
