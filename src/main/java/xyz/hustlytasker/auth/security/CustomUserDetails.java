package xyz.hustlytasker.auth.security;

import lombok.Getter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import xyz.hustlytasker.user.entity.User;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;

@Getter
public class CustomUserDetails implements UserDetails {

    private final User user;

    // Claim tuỳ chọn từ JWT (F02) — Profile mà user đang chọn làm active context.
    // Không thuộc entity User, chỉ tồn tại trong phạm vi request/token hiện tại.
    @lombok.Setter
    private String activeProfileId;

    // P5 - ID của người admin đang "đóng vai" user này. Nếu null tức là user tự đăng nhập.
    @lombok.Setter
    private String impersonatorId;

    // QA VQ-08 — claim `sid` of the access token: the sign-in (Session.familyId) this request belongs to. Null only for a token
    // minted before that change. Logout, revert and the profile switch pass it on, so they act on THIS sign-in.
    @lombok.Setter
    private String sessionId;

    public CustomUserDetails(User user) {
        this.user = user;
    }

    public String getId() {
        return user.getId();
    }

    public Integer getSessionVersion() {
        return user.getSessionVersion();
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        if (user.getRole() == null) {
            return Collections.emptyList();
        }
        return Collections.singletonList(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()));
    }

    @Override
    public String getPassword() {
        return user.getPassword();
    }

    @Override
    public String getUsername() {
        return user.getUsername();
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    /**
     * AF E0 (AF-13): trước đây chỉ đọc {@code lockedUntil}, nên một tài khoản role {@code LOCKED} vẫn dùng access token
     * còn hạn bình thường. Vị ngữ chung ở {@link User#isLockedAt} — cùng một câu cho filter, login, refresh, OAuth.
     */
    @Override
    public boolean isAccountNonLocked() {
        return !user.isLockedAt(LocalDateTime.now());
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }
}
