package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.request.UpdateBonusConfigRequest;
import xyz.hustlytasker.payroll.dto.response.BonusConfigResponse;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.4, §4.5) — the profile's bonus tiers ({@code BonusTier}, up to 10), read and
 * replaced as one list. The legacy {@code BonusConfig} table (the old three cells) is gone: V83 copied it into tiers 1..3 and
 * round E's V86 dropped it. Only this service, its DTOs and the route ({@code /profiles/{id}/bonus-config}) keep the old name.
 */
public interface BonusConfigService {

    /** Profile ADMIN. No tier yet is the common case: an empty list, not a 404. */
    BonusConfigResponse getBonusConfig(String callerUserId, String profileId);

    /** Profile ADMIN, write allowed, PAYROLL_FULL. Replaces the whole list; 1596 when a tier breaks the rules. */
    BonusConfigResponse updateBonusConfig(String callerUserId, String profileId, UpdateBonusConfigRequest request);
}
