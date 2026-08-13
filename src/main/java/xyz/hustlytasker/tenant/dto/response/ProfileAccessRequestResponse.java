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

    public static ProfileAccessRequestResponse fromEntity(ProfileAccessRequest request) {
        return ProfileAccessRequestResponse.builder()
                .id(request.getId())
                .userId(request.getUserId())
                .targetProfileId(request.getTargetProfileId())
                .requestedById(request.getRequestedById())
                .approvedById(request.getApprovedById())
                .status(request.getStatus())
                .createdAt(request.getCreatedAt())
                .build();
    }
}
