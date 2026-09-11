package xyz.hustlytasker.review.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV F5 — body của {@code POST /api/v1/review/shares/{id}/revoke}, theo diagram F07 {@code setShareRevoked(id, revoked)}:
 * {@code revoked=false} mở lại link. Body vắng = thu hồi.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetShareRevokedRequest {

    /** null = thu hồi (xem javadoc class); {@code Boolean} vì lý do ở {@code CreateShareLinkRequest}. */
    private Boolean revoked;
}
