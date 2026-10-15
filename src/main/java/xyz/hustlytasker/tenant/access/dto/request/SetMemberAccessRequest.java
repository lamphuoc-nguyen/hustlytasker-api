package xyz.hustlytasker.tenant.access.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * {@code PUT /workspaces/{ws}/members/{userId}/access/{permission}}. Strings, not enums, so an unknown value is the
 * documented 1611 instead of a generic body error. {@code clientIds}: required (non-empty) for PROJECTS, refused otherwise.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetMemberAccessRequest {
    private String mode;
    private List<Integer> clientIds;
}
