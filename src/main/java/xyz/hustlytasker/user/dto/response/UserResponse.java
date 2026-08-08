package xyz.hustlytasker.user.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.entity.User;

@Data
@Builder
public class UserResponse {
    private String id;
    private String username;
    private String email;
    private UserRole role;
    private String avatarUrl;
    private String displayName;
    private Boolean emailVerified;

    public static UserResponse fromEntity(User user) {
        return UserResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .role(user.getRole())
                .avatarUrl(user.getAvatarUrl())
                .displayName(user.getDisplayName())
                .emailVerified(user.getEmailVerified())
                .build();
    }
}