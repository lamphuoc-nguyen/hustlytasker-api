package xyz.hustlytasker.user.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.BaseEntity;

import java.time.LocalDateTime;

/**
 * <h2>{@code @DynamicUpdate} — AF-15 / D-AF-19, không phải tối ưu hoá</h2>
 * Không có nó, Hibernate {@code UPDATE} MỌI cột từ ảnh chụp lúc đọc. {@code login}, OAuth, {@code changePassword},
 * {@code resetPassword} đều đọc {@code User} rồi ghi vài cột; một lượt khoá tài khoản commit chen giữa sẽ bị lượt ghi đó đè
 * {@code role} về giá trị cũ — khoá biến mất im lặng. Chỉ ghi cột đã đổi thì hai lượt ghi rời cột không đè nhau. Không dùng
 * {@code @Version}: mọi lượt đăng nhập song song với một lượt ghi bất kỳ sẽ thành {@code OptimisticLockException}. Test tất định:
 * {@code UserAdminIntegrationTest.aWriteThatReadTheRowBeforeTheLock_cannotUndoItWhenItFlushes}.
 */
@Entity
@DynamicUpdate
@Table(name = "\"User\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID) // Sử dụng chuẩn mới của JPA 3.1+
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "username", nullable = false, unique = true, columnDefinition = "text")
    private String username;

    @Column(name = "password", columnDefinition = "text")
    private String password;

    @Builder.Default
    @Column(name = "\"isTreasurer\"", nullable = false)
    private Boolean isTreasurer = false;

    @Column(name = "email", columnDefinition = "text")
    private String email;

    @Column(name = "nickname", columnDefinition = "text")
    private String nickname;

    @Column(name = "\"phoneNumber\"", columnDefinition = "text")
    private String phoneNumber;

    @Column(name = "\"paymentAccountNum\"", columnDefinition = "text")
    private String paymentAccountNum;

    @Column(name = "\"paymentBankName\"", columnDefinition = "text")
    private String paymentBankName;

    @Column(name = "\"paymentQrUrl\"", columnDefinition = "text")
    private String paymentQrUrl;

    @Column(name = "\"agencyId\"", columnDefinition = "text")
    private String agencyId;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "role", nullable = false)
    private UserRole role = UserRole.USER;

    /**
     * AF E2 (V26, D-AF-17): role ngay trước khi ADMIN hệ thống khoá tài khoản; NULL khi không khoá hoặc bị khoá ngoài endpoint
     * (script hệ cũ). Chỉ hai lệnh native {@code UserRepository.lockIfLockable}/{@code unlockIfLocked} ghi cột này.
     */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "\"roleBeforeLock\"")
    private UserRole roleBeforeLock;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Builder.Default
    @Column(name = "\"hasAcceptedTerms\"", nullable = false)
    private Boolean hasAcceptedTerms = false;

    @Column(name = "\"termsAcceptedAt\"")
    private LocalDateTime termsAcceptedAt;

    @Column(name = "\"avatarUrl\"", columnDefinition = "text")
    private String avatarUrl;

    @Column(name = "\"displayName\"", columnDefinition = "text")
    private String displayName;

    @Builder.Default
    @Column(name = "\"emailVerified\"", nullable = false)
    private Boolean emailVerified = false;

    @Column(name = "\"emailVerifiedAt\"")
    private LocalDateTime emailVerifiedAt;

    @Builder.Default
    @Column(name = "\"failedLoginAttempts\"", nullable = false)
    private Integer failedLoginAttempts = 0;

    @Builder.Default
    @Column(name = "\"hasCompletedEmailMigration\"", nullable = false)
    private Boolean hasCompletedEmailMigration = false;

    @Column(name = "\"lastLoginAt\"")
    private LocalDateTime lastLoginAt;

    @Column(name = "\"lastLoginIp\"", columnDefinition = "text")
    private String lastLoginIp;

    @Column(name = "\"lastPasswordChangedAt\"")
    private LocalDateTime lastPasswordChangedAt;

    @Column(name = "\"lockedUntil\"")
    private LocalDateTime lockedUntil;

    @Builder.Default
    @Column(name = "\"sessionVersion\"", nullable = false)
    private Integer sessionVersion = 0;

    @Builder.Default
    @Column(name = "\"allowExternalInvites\"", nullable = false)
    private Boolean allowExternalInvites = true;

    @Column(name = "\"clientId\"")
    private Integer clientId;

    @Builder.Default
    @Column(name = "\"usernameSetByUser\"", nullable = false)
    private Boolean usernameSetByUser = false;

    @Builder.Default
    @Column(name = "\"authProvider\"", columnDefinition = "text")
    private String authProvider = "email";

    @Column(name = "\"googleId\"", columnDefinition = "text", unique = true)
    private String googleId;

    /**
     * V108 (deadline time zones) — the person's IANA time zone ("Europe/London"), set from PATCH /users/me (the web sends
     * the browser's zone). Null = Asia/Ho_Chi_Minh. Notices, e-mails and exports show deadlines to this person in it, and a
     * deadline they set without naming a zone is read in it.
     */
    @Column(name = "\"timeZone\"", columnDefinition = "text")
    private String timeZone;

    /**
     * AF E0 (AF-13, D-AF-20) — một vị ngữ khoá cho MỌI cửa phát/nhận token ({@code JwtAuthenticationFilter} qua
     * {@code CustomUserDetails}, {@code login}, {@code refresh}, {@code loginWithOAuth2}, {@code impersonate}). Khoá có hai
     * dạng độc lập: role {@code LOCKED} (khoá thủ công, vĩnh viễn — admin hoặc script hệ cũ) và {@code lockedUntil} (khoá
     * tạm sau 5 lần sai mật khẩu). Trước E0 chỉ {@code impersonate} đọc vế thứ nhất, nên tài khoản LOCKED đăng nhập được.
     *
     * <p>OC B6 (OPEN_ITEMS N57, Q-OC-6 = b, 2026-09-17): role {@code CLIENT} toàn cục cũng bị khoá ở mọi cửa. Java không bao giờ
     * tạo role này (đăng ký/Google ⇒ USER); hàng CLIENT là tồn dư của cổng khách theo tài khoản mà hệ cũ đã gỡ — khách vào bằng
     * link {@code /share/{token}}, còn middleware hệ cũ đẩy mọi phiên CLIENT về /login. Trước bản vá CLIENT đăng nhập/refresh/OAuth
     * như nhân viên. Muốn dùng lại tài khoản: admin khoá rồi mở khoá với role USER ({@code UserAdminServiceImpl.unlock}).
     */
    public boolean isLockedAt(LocalDateTime now) {
        return role == UserRole.LOCKED || role == UserRole.CLIENT || (lockedUntil != null && now.isBefore(lockedUntil));
    }

    /**
     * QA VQ-35 — the one form an e-mail address is stored and looked up in: trimmed and lower-cased ({@code null} for blank), so
     * "Ann@Mail.com " and "ann@mail.com" are one account (V78 unique index on {@code lower(email)}).
     */
    public static String normalizeEmail(String email) {
        if (email == null) {
            return null;
        }
        String trimmed = email.trim();
        return trimmed.isEmpty() ? null : trimmed.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * QA VQ-35 — every new account stores its e-mail normalised, whichever writer creates it (signup and Google sign-in do it
     * already; this keeps any future writer from storing a second spelling). Existing rows are not rewritten.
     */
    @PrePersist
    void normalizeEmailBeforeInsert() {
        this.email = normalizeEmail(this.email);
    }
}