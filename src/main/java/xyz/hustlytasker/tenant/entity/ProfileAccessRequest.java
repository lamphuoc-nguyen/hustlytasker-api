package xyz.hustlytasker.tenant.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;

@Entity
@Table(name = "\"ProfileAccessRequest\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProfileAccessRequest extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"targetProfileId\"", nullable = false, columnDefinition = "text")
    private String targetProfileId;

    @Column(name = "\"requestedById\"", nullable = false, columnDefinition = "text")
    private String requestedById;

    @Column(name = "\"approvedById\"", columnDefinition = "text")
    private String approvedById;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private AccessRequestStatus status = AccessRequestStatus.PENDING;
}
