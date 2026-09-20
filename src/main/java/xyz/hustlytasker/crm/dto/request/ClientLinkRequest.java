package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.crm.entity.ClientLinkAccess;

/**
 * Create or replace one project link — the three fields the card edits. The URL shape (http/https with a
 * host) is checked in the service, where the error code can be specific.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientLinkRequest {

    @NotBlank(message = "url không được để trống")
    @Size(max = 2048, message = "url tối đa 2048 ký tự")
    private String url;

    @NotBlank(message = "label không được để trống")
    @Size(max = 120, message = "label tối đa 120 ký tự")
    private String label;

    @NotNull(message = "access không được để trống")
    private ClientLinkAccess access;
}
