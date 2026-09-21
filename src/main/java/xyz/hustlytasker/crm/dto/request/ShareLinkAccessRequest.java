package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * VX-D28 — what a project link lets its holder do and for how long. {@code expiresInDays} null = never expires.
 * {@code guestEmail} only on create: the link is then that guest's, and it is emailed to them.
 */
public record ShareLinkAccessRequest(
        @NotNull(message = "role is required") PortalLinkRole role,
        @Min(value = 1, message = "expiresInDays tối thiểu 1") @Max(value = 365, message = "expiresInDays tối đa 365")
        Integer expiresInDays,
        @Email(message = "Email không hợp lệ") @Size(max = 254) String guestEmail,
        /** Update only: true keeps the link's current expiry and ignores {@code expiresInDays}. */
        Boolean keepExpiry
) {

    /** Viewer reads; Commenter also comments; Approver also approves or asks for changes. */
    public enum PortalLinkRole {
        VIEWER, COMMENTER, APPROVER;

        public boolean canComment() {
            return this != VIEWER;
        }

        public boolean canApprove() {
            return this == APPROVER;
        }

        public String label() {
            return switch (this) {
                case VIEWER -> "Viewer";
                case COMMENTER -> "Commenter";
                case APPROVER -> "Approver";
            };
        }

        public static PortalLinkRole of(boolean canComment, boolean canApprove) {
            // Approve without comment isn't a role the dialog offers; it reads as Approver (it can decide).
            return canApprove ? APPROVER : canComment ? COMMENTER : VIEWER;
        }
    }
}
