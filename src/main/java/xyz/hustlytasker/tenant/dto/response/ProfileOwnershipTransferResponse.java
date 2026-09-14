package xyz.hustlytasker.tenant.dto.response;

import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProfileOwnershipTransferResponse {

    private String profileId;
    private String newOwnerUserId;
    /** Số workspace (mọi trạng thái, kể cả thùng rác) người gọi đang sở hữu và đã đổi chủ theo profile — AF D3, Q-AF-2 (c). */
    private int workspacesTransferred;
}
