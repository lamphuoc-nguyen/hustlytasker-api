package xyz.hustlytasker.user.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.user.entity.User;

@Data
@Builder
public class UserPublicResponse {
    private String id;
    private String username;
    private String displayName;
    private String avatarUrl;

    public static UserPublicResponse fromEntity(User user) {
        return UserPublicResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .displayName(user.getDisplayName())
                .avatarUrl(user.getAvatarUrl())
                .build();
    }
}
