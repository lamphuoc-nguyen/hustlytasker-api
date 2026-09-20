package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** A project's brief — {@code brief} is {@code null} (and the stamps too) until someone writes one. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientBriefResponse {

    private Integer clientId;
    private String brief;
    private LocalDateTime updatedAt;
    private String updatedById;
}
