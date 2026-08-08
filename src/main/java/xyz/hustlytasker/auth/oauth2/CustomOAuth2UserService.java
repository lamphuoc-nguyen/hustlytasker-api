package xyz.hustlytasker.auth.oauth2;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.service.UserService;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class CustomOAuth2UserService extends DefaultOAuth2UserService {

    private final UserService userService;

    @Override
    @Transactional
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        OAuth2User oAuth2User = super.loadUser(userRequest);
        Map<String, Object> attributes = oAuth2User.getAttributes();

        String googleId = (String) attributes.get("sub");
        String email = (String) attributes.get("email");
        String name = (String) attributes.get("name");
        String picture = (String) attributes.get("picture");

        if (email == null || email.isBlank()) {
            throw new OAuth2AuthenticationException("Email not provided by Google OAuth2 provider");
        }

        final String normalizedEmail = email.toLowerCase().trim();

        // Match existing user by googleId or email
        Optional<User> existingUserOpt = userService.findByGoogleId(googleId)
                .or(() -> userService.findByEmail(normalizedEmail));

        User user;
        if (existingUserOpt.isPresent()) {
            user = existingUserOpt.get();
            // Link account if needed
            if (user.getGoogleId() == null) {
                user.setGoogleId(googleId);
            }
            if (user.getAvatarUrl() == null && picture != null) {
                user.setAvatarUrl(picture);
            }
            user.setLastLoginAt(LocalDateTime.now());
            userService.save(user);
        } else {
            // Create new Google OAuth2 user
            String username = email.split("@")[0] + "_" + googleId.substring(Math.max(0, googleId.length() - 4));
            user = User.builder()
                    .username(username)
                    .email(email)
                    .displayName(name != null ? name : username)
                    .avatarUrl(picture)
                    .googleId(googleId)
                    .authProvider("GOOGLE")
                    .password(null) // Password is null for pure OAuth2 users
                    .emailVerified(true)
                    .emailVerifiedAt(LocalDateTime.now())
                    .role(UserRole.USER)
                    .sessionVersion(0)
                    .failedLoginAttempts(0)
                    .build();
            user = userService.save(user);
        }

        return oAuth2User;
    }
}
