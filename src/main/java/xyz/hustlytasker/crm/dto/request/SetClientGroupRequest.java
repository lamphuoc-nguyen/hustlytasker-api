package xyz.hustlytasker.crm.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.client.entity.ClientGroup;

/**
 * Puts a root client under a sidebar group, or takes it out of one — same narrow-PATCH precedent as
 * {@link SetClientAcceptsRequestsRequest}. {@code group} is deliberately nullable: {@code null} (or an
 * omitted field) clears the group, which is a real choice in the UI, not a missing value.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetClientGroupRequest {

    private ClientGroup group;
}
