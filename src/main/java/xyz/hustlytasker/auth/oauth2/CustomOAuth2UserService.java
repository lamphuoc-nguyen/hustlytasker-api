package xyz.hustlytasker.auth.oauth2;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.repository.SessionRepository;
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

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    private final UserService userService;
    private final SessionRepository sessionRepository;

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

    // Toàn bộ phần dưới (link account theo email, đánh dấu emailVerified, guard chống
    // pre-hijacking) đứng trên giả định "Google đã xác thực chủ sở hữu email này". Với Google
    // Workspace, userinfo có thể trả email_verified=false — lúc đó giả định sai và link theo
    // email trở thành đường chiếm account. Chỉ chấp nhận khi claim vắng mặt hoặc đúng true.
    Object emailVerifiedClaim = attributes.get("email_verified");
    if (Boolean.FALSE.equals(emailVerifiedClaim) || "false".equals(emailVerifiedClaim)) {
        AUDIT_LOG.warn("event=OAUTH_REJECTED_UNVERIFIED_EMAIL email={}", email.toLowerCase().trim());
        throw new OAuth2AuthenticationException("Google account email is not verified");
    }

    final String normalizedEmail = email.toLowerCase().trim();

    Optional<User> existingUserOpt = userService.findByGoogleId(googleId)
            .or(() -> userService.findByEmail(normalizedEmail));

    User user;
    if (existingUserOpt.isPresent()) {
        user = existingUserOpt.get();
        boolean isNewLinkViaEmail = user.getGoogleId() == null;

        // Account pre-hijacking guard: nếu account cục bộ này chưa từng verify email
        // và có password (tức là được tạo qua /signup, có thể do kẻ tấn công tự đăng ký
        // trước bằng email của nạn nhân để chờ chiếm quyền), thì việc Google xác thực
        // chủ sở hữu thật của email KHÔNG được kế thừa password cũ đó. Vô hiệu hoá
        // password cũ + bump sessionVersion + thu hồi toàn bộ session hiện có trước khi
        // đánh dấu verified, để không ai dùng được password đã đặt trước đó nữa.
        if (isNewLinkViaEmail && Boolean.FALSE.equals(user.getEmailVerified()) && user.getPassword() != null) {
            user.setPassword(null);
            user.setSessionVersion(user.getSessionVersion() + 1);
            sessionRepository.revokeAllByUserId(user.getId(), LocalDateTime.now());
            AUDIT_LOG.warn("event=OAUTH_LINK_STALE_PASSWORD_INVALIDATED userId={} email={}", user.getId(), normalizedEmail);
        }

        if (isNewLinkViaEmail) {
            user.setGoogleId(googleId);
        }
        if (user.getAvatarUrl() == null && picture != null) {
            user.setAvatarUrl(picture);
        }
        // Google đã tự xác thực quyền sở hữu email này -> nếu account cũ
        // (signup local) chưa verify, đánh dấu verified luôn khi link.
        if (Boolean.FALSE.equals(user.getEmailVerified())) {
            user.setEmailVerified(true);
            user.setEmailVerifiedAt(LocalDateTime.now());
        }
        userService.save(user);
        // Không set lastLoginAt/lastLoginIp ở đây nữa — để AuthService.loginWithOAuth2()
        // làm việc này (có kèm ipAddress thật, service này không có request context).
    } else {
        String username = email.split("@")[0] + "_" + googleId.substring(Math.max(0, googleId.length() - 4));
        user = User.builder()
                .username(username)
                .email(normalizedEmail)
                .displayName(name != null ? name : username)
                .avatarUrl(picture)
                .googleId(googleId)
                .authProvider("GOOGLE")
                .password(null)
                .emailVerified(true)
                .emailVerifiedAt(LocalDateTime.now())
                .role(UserRole.USER)
                .sessionVersion(0)
                .failedLoginAttempts(0)
                .build();
        // QA VQ-35: createUser refuses an address another account already holds in any case — the look-up above ignores case
        // too, so this only fires when a second sign-in for the same new address won the race (V78 unique index). The flow then
        // ends on the login page's ?error=oauth2; signing in again links to the account the other request created.
        try {
            user = userService.createUser(user);
        } catch (xyz.hustlytasker.common.exception.AppException duplicate) {
            AUDIT_LOG.warn("event=OAUTH_SIGNUP_DUPLICATE_ACCOUNT email={}", normalizedEmail);
            throw new OAuth2AuthenticationException(new org.springframework.security.oauth2.core.OAuth2Error("account_exists"),
                    "An account with this email already exists", duplicate);
        }
    }

    // Trước đây return thẳng oAuth2User gốc -> success handler không biết userId nội bộ.
    return new CustomOAuth2User(oAuth2User, user.getId());
}
}
