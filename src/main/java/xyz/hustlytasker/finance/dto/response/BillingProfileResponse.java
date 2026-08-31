package xyz.hustlytasker.finance.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** F14 msg#11-13 {@code getBillingProfiles}, và trả về của {@code createBillingProfile}/
 * {@code updateBillingProfile} (D8). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingProfileResponse {

    private String id;
    private String profileName;
    private String beneficiaryName;
    private String bankName;
    private String accountNumber;
    private String swiftCode;
    private String address;
    private String currency;
    private Boolean isDefault;
}
