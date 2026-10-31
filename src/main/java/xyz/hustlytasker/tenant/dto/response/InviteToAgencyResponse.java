package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class InviteToAgencyResponse {
    private String invitationId;
    private boolean reinvite;
}
