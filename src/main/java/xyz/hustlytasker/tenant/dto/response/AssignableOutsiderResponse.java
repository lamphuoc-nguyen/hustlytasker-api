package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.user.entity.User;

/** An active agency member who is not in this folder: assigning them a task here adds them to it as Editor. */
@Data
@Builder
public class AssignableOutsiderResponse {
    private String userId;
    private String username;
    private String displayName;
    private String avatarUrl;

    public static AssignableOutsiderResponse of(User user) {
        return AssignableOutsiderResponse.builder()
                .userId(user.getId())
                .username(user.getUsername())
                .displayName(user.getDisplayName())
                .avatarUrl(user.getAvatarUrl())
                .build();
    }
}
