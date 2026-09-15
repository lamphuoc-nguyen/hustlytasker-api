package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TransferProfileOwnershipRequest {

    @NotBlank(message = "Người nhận quyền sở hữu không được để trống")
    private String targetUserId;
}
