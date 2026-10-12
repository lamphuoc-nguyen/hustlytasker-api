package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.crm.entity.ClientContact;

import java.time.LocalDateTime;

/**
 * W5-C — a client contact as OWNER/ADMIN see it. The Slack webhook is a secret and never leaves the server: only
 * {@link #slackWebhookConfigured} and its last 4 characters ("configured …abcd").
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientContactResponse {

    private String id;
    /** The brand (root client). */
    private Integer clientId;
    /** A project (sub-client) of the brand; null = the whole brand. */
    private Integer projectId;
    private String name;
    private String email;
    private String phoneE164;
    private boolean slackWebhookConfigured;
    private String slackWebhookLast4;
    private boolean emailEnabled;
    private boolean whatsappEnabled;
    private boolean slackEnabled;
    /** The person used the unsubscribe link of a client email: no email reaches them until their address changes. */
    private boolean emailUnsubscribed;
    private String note;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime archivedAt;

    public static ClientContactResponse fromEntity(ClientContact c) {
        boolean slack = c.getSlackWebhookEncrypted() != null;
        return ClientContactResponse.builder()
                .id(c.getId())
                .clientId(c.getClientId())
                .projectId(c.getProjectId())
                .name(c.getName())
                .email(c.getEmail())
                .phoneE164(c.getPhoneE164())
                .slackWebhookConfigured(slack)
                .slackWebhookLast4(slack ? c.getSlackWebhookLast4() : null)
                .emailEnabled(c.isEmailEnabled())
                .whatsappEnabled(c.isWhatsappEnabled())
                .slackEnabled(c.isSlackEnabled())
                .emailUnsubscribed(c.getEmailUnsubscribedAt() != null)
                .note(c.getNote())
                .createdAt(c.getCreatedAt())
                .updatedAt(c.getUpdatedAt())
                .archivedAt(c.getArchivedAt())
                .build();
    }
}
