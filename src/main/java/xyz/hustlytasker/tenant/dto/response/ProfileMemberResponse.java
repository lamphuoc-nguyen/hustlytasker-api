package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;

import java.time.LocalDateTime;

@Data
@Builder
public class ProfileMemberResponse {
    private String userId;
    private ProfileRole role;
    private LocalDateTime grantedAt;
    private String username;
    private String displayName;
    private String avatarUrl;

    public static ProfileMemberResponse fromEntity(
            ProfileAccess access, String username, String displayName, String avatarUrl) {
        return ProfileMemberResponse.builder()
                .userId(access.getUserId())
                .role(access.getRole())
                .grantedAt(access.getGrantedAt())
                .username(username)
                .displayName(displayName)
                .avatarUrl(avatarUrl)
                .build();
    }
}
