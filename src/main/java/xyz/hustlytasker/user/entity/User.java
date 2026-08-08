package xyz.hustlytasker.user.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.BaseEntity;

import java.time.LocalDateTime;

@Entity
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
}