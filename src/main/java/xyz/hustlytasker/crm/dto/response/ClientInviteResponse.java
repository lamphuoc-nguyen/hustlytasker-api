package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;

/**
 * W5-C — one invite on a task's Share dialog: who, on which channels they will hear from us, and its state. Never the
 * token or the personal link (the contact receives it; staff do not need it).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientInviteResponse {

    /** ACTIVE (never opened), OPENED, REVOKED, CONTACT_ARCHIVED. */
    public enum Status { ACTIVE, OPENED, REVOKED, CONTACT_ARCHIVED }

    private String id;
    private String taskId;
    private String contactId;
    private String contactName;
    /** The contact's project (sub-client) scope; null = the whole brand. */
    private Integer contactProjectId;
    /** EMAIL / WHATSAPP / SLACK — enabled, with an address, email not unsubscribed. */
    private List<String> channels;
    private Status status;
    /** POST only: true when the contact already had a live invite on this task (no second link was made). */
    private Boolean reused;
    private String createdById;
    private LocalDateTime createdAt;
    private LocalDateTime lastOpenedAt;
    private LocalDateTime revokedAt;
}
