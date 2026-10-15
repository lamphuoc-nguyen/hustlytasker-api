package xyz.hustlytasker.tenant.access.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.io.Serializable;
import java.time.LocalDateTime;

/** One project a Supervisor manages (V88): their role-default view scope. None = own tasks only, never every project. */
@Entity
@Table(name = "\"SupervisorManagedProject\"", schema = "public")
@IdClass(SupervisorManagedProject.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SupervisorManagedProject implements WorkspaceScopedEntity {

    @Id
    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Id
    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Id
    @Column(name = "\"clientId\"", nullable = false)
    private Integer clientId;

    @Column(name = "\"assignedById\"", columnDefinition = "text")
    private String assignedById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String workspaceId;
        private String userId;
        private Integer clientId;
    }
}
