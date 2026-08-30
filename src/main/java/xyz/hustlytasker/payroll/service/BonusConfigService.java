package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.request.UpdateBonusConfigRequest;
import xyz.hustlytasker.payroll.dto.response.BonusConfigResponse;

public interface BonusConfigService {

    /**
     * D9 promoted finding: absence is the COMMON case (measured on Neon, exactly 1 Profile configured
     * out of however many exist) — returns a default (all disabled, 0%) shape with a null {@code id}
     * rather than throwing, so a settings screen has something to render before the first save.
     */
    BonusConfigResponse getBonusConfig(String callerUserId, String profileId);

    /** Upsert — the class diagram draws no separate "create" endpoint, so update creates on first save. */
    BonusConfigResponse updateBonusConfig(String callerUserId, String profileId, UpdateBonusConfigRequest request);
}
