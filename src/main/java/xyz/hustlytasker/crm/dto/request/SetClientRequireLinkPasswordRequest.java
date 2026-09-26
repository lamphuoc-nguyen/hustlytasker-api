package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * VX-R08 — turns a brand's "client links need a password" rule on or off. One field, same narrow-PATCH precedent as
 * {@link SetClientAcceptsRequestsRequest}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetClientRequireLinkPasswordRequest {

    @NotNull(message = "requireLinkPassword không được để trống")
    private Boolean requireLinkPassword;
}
