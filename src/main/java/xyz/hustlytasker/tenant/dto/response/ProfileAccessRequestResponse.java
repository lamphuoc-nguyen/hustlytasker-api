package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.AccessRequestStatus;
import xyz.hustlytasker.tenant.entity.ProfileAccessRequest;

import java.time.LocalDateTime;

@Data
@Builder
public class ProfileAccessRequestResponse {
    private String id;
    private String userId;
    private String targetProfileId;
    private String requestedById;
    private String approvedById;
    private AccessRequestStatus status;
    private LocalDateTime createdAt;

    // Who is asking. Only the pending roster (E5) fills these: the requester isn't on the target
    // Profile's roster yet, so without them an approver sees nothing but a user id.
    private String username;
    private String displayName;
    private String avatarUrl;

    public static ProfileAccessRequestResponse fromEntity(ProfileAccessRequest request) {
        return fromEntity(request, null, null, null);
    }

    public static ProfileAccessRequestResponse fromEntity(
            ProfileAccessRequest request, String username, String displayName, String avatarUrl) {
        return ProfileAccessRequestResponse.builder()
                .id(request.getId())
                .userId(request.getUserId())
                .targetProfileId(request.getTargetProfileId())
                .requestedById(request.getRequestedById())
                .approvedById(request.getApprovedById())
                .status(request.getStatus())
                .createdAt(request.getCreatedAt())
                .username(username)
                .displayName(displayName)
                .avatarUrl(avatarUrl)
                .build();
    }
}
