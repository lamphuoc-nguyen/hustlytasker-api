package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileInvitation;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;

import java.time.LocalDateTime;

@Data
@Builder
public class ProfileResponse {
    private String id;
    private String name;
    private String bannerUrl;
    private String logoUrl;
    private ProfileStatus status;
    private LocalDateTime createdAt;

    // Chỉ set khi trả về trong ngữ cảnh "profile của chính user" (vd. GET /profiles/me)
    private ProfileRole role;
    /** Whether the web offers "Invite to agency": the server's rule, read here so no client repeats it. */
    private boolean canInviteToAgency;

    public static ProfileResponse fromEntity(Profile profile) {
        return fromEntity(profile, null);
    }

    public static ProfileResponse fromEntity(Profile profile, ProfileRole role) {
        return ProfileResponse.builder()
                .id(profile.getId())
                .name(profile.getName())
                .bannerUrl(profile.getBannerUrl())
                .logoUrl(profile.getLogoUrl())
                .status(profile.getStatus())
                .createdAt(profile.getCreatedAt())
                .role(role)
                .canInviteToAgency(role != null && role.isAtLeast(ProfileInvitation.MIN_INVITER_ROLE))
                .build();
    }
}
