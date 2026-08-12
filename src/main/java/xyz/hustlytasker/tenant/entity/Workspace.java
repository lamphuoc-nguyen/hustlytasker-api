package xyz.hustlytasker.tenant.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;

import java.time.LocalDateTime;

@Entity
@Table(name = "\"Workspace\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Workspace extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Builder.Default
    @Column(name = "\"marketplaceOpen\"", nullable = false)
    private Boolean marketplaceOpen = true;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private WorkspaceStatus status = WorkspaceStatus.ACTIVE;

    @Column(name = "\"deletedAt\"")
    private LocalDateTime deletedAt;

    @Column(name = "\"hardDeleteAfter\"")
    private LocalDateTime hardDeleteAfter;

    // E2 fix: nguồn sự thật có cấu trúc cho rollover — thay vì parse lại tên hiển thị "Tháng M/YYYY".
    // Null với workspace không thuộc chu kỳ payroll (đặt tên tự do qua D1).
    @Column(name = "\"cycleMonth\"")
    private Integer cycleMonth;

    @Column(name = "\"cycleYear\"")
    private Integer cycleYear;
}
