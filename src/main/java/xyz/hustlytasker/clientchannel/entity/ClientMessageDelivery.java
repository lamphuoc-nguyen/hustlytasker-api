package xyz.hustlytasker.clientchannel.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * W5-C (V73) — one client message to one person on one channel: the delivery log AND the dedupe
 * ({@code UNIQUE(eventKey, recipientKey, channel)}). Rows are written by native claim / id-scoped update only
 * ({@code ClientMessageDeliveryRepository}); the entity exists for reads and for {@code SchemaEntityAlignmentTest}.
 */
@Entity
@Table(name = "\"ClientMessageDelivery\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientMessageDelivery implements WorkspaceScopedEntity {

    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"taskId\"", columnDefinition = "text")
    private String taskId;

    @Column(name = "\"contactId\"", columnDefinition = "text")
    private String contactId;

    /** Normalised email / E.164 phone / contact id (Slack) — never a secret. */
    @Column(name = "\"recipientKey\"", nullable = false, columnDefinition = "text")
    private String recipientKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "channel", nullable = false, columnDefinition = "text")
    private ClientChannel channel;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, columnDefinition = "text")
    private ClientMessageKind kind;

    @Column(name = "\"eventKey\"", nullable = false, columnDefinition = "text")
    private String eventKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private ClientDeliveryStatus status;

    @Column(name = "error", columnDefinition = "text")
    private String error;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
