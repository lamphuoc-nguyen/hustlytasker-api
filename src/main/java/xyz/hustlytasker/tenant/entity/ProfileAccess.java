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
public class ProfileAccess {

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
