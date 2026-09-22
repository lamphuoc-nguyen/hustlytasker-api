package xyz.hustlytasker.tenant.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

@Entity
@Table(name = "\"ProfileAccess\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
// OC D10 (OPEN_ITEMS N16): quyền của một người trên MỘT profile ⇒ khai ProfileScopedEntity cho trục thứ hai của
// WorkspaceScopedRepositoryTest (query theo userId xuyên profile phải khai @CrossProfileQuery).
public class ProfileAccess implements xyz.hustlytasker.common.entity.ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"profileId\"", nullable = false, columnDefinition = "text")
    private String profileId;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "role", nullable = false)
    private ProfileRole role = ProfileRole.USER;

    // Chỉ có giá trị khi role=CLIENT; FK ON DELETE SET NULL ở DB.
    @Column(name = "\"clientId\"")
    private Integer clientId;

    @Builder.Default
    @Column(name = "\"grantedAt\"", nullable = false, updatable = false)
    private LocalDateTime grantedAt = LocalDateTime.now();
}
