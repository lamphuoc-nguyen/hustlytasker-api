package xyz.hustlytasker.billing.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.AgencyBrand;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.billing.service.Entitlements;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.tenant.entity.PortalAppearance;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

@Service
@RequiredArgsConstructor
public class AgencyBrandServiceImpl implements AgencyBrandService {

    /** Cờ gói trong {@code Plan.features} (V17: STUDIO/AGENCY/SCALE đều có). */
    static final String WHITE_LABEL = "WHITE_LABEL";

    private final ProfileRepository profileRepository;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;

    @Override
    @Transactional(readOnly = true)
    public AgencyBrand forProfile(String profileId) {
        Profile profile = profileId == null ? null : profileRepository.findById(profileId).orElse(null);
        if (profile == null) {
            return AgencyBrand.unknown();
        }
        PortalAppearance appearance = PortalAppearance.read(profile.getSettings());
        return new AgencyBrand(profile.getName(), profile.getLogoUrl(), appearance.accent(),
                appearance.showAgencyBranding(), whiteLabel(profileId));
    }

    @Override
    @Transactional(readOnly = true)
    public AgencyBrand forWorkspace(String workspaceId) {
        String profileId = workspaceId == null ? null
                : workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).orElse(null);
        return forProfile(profileId);
    }

    /**
     * D-OC-2 (Q-OC-20): đúng điều kiện {@code requireFeature(profileId, WHITE_LABEL)} cho qua — chưa cưỡng chế ⇒ mọi
     * agency; đã cưỡng chế ⇒ gói có cờ và không LOCKED (GRACE vẫn giữ quyền của gói). Trả boolean, không ném: thư và
     * trang khách vẫn đi, chỉ đổi thương hiệu.
     */
    private boolean whiteLabel(String profileId) {
        Entitlements ent = entitlementsService.getEntitlements(profileId);
        return !ent.enforced() || (!ent.isLocked() && ent.hasFeature(WHITE_LABEL));
    }
}
