package xyz.hustlytasker.integration.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import xyz.hustlytasker.integration.entity.IntegrationToken;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IntegrationResponse {
    private String id;
    private String provider;
    private String accountEmail;
    private LocalDateTime expiresAt;
    private LocalDateTime createdAt;

    public static IntegrationResponse fromEntity(IntegrationToken token) {
        return IntegrationResponse.builder()
            .id(token.getId())
            .provider(token.getProvider())
            .accountEmail(token.getAccountEmail())
            .expiresAt(token.getExpiresAt())
            .createdAt(token.getCreatedAt())
            .build();
    }
}
