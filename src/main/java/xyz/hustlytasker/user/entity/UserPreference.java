package xyz.hustlytasker.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import xyz.hustlytasker.common.entity.BaseEntity;

/**
 * VX-R02 — one account's own interface preferences (V52). Today that is only the view a project opens in; the table
 * exists so a preference isn't smuggled into {@code UserDashboardLayout}, where "no row" already means something else.
 *
 * <p>Null {@code defaultProjectView} = the page's own default. This is a preference, never a permission: what someone
 * may see is decided elsewhere, and this only chooses which of their views appears first.
 */
@Entity
@Table(name = "\"UserPreference\"", schema = "public")
@jakarta.persistence.EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserPreference extends BaseEntity {

    @Id
    @Column(name = "\"userId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String userId;

    /** {@code list} | {@code kanban} | {@code folders}, or null for the page's default. */
    @Column(name = "\"defaultProjectView\"", columnDefinition = "text")
    private String defaultProjectView;
}
