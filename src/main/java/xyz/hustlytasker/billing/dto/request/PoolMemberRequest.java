package xyz.hustlytasker.billing.dto.request;

import jakarta.validation.constraints.NotBlank;

/** Q-A2-3: chủ gói gắn một profile khác (mà mình cũng là OWNER) vào pool 1/3/5. */
public record PoolMemberRequest(
        @NotBlank String profileId
) {
}
