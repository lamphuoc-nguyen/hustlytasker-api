package xyz.hustlytasker.billing.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.service.AgencyBrand;
import xyz.hustlytasker.billing.service.EntitlementStatus;
import xyz.hustlytasker.billing.service.Entitlements;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OC F1 (BG6) — D-OC-2: {@code whiteLabel} đúng bằng "{@code requireFeature(WHITE_LABEL)} sẽ cho qua", không ném.
 * Phép dẫn xuất ACTIVE/GRACE/LOCKED có test riêng ({@code EntitlementsCalculatorTest}); ở đây chỉ ghim luật đọc trên
 * một {@link Entitlements} đã dẫn xuất, cộng việc chép thương hiệu từ {@code Profile}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgencyBrandServiceImplTest {

    private static final String PROFILE_ID = "profile-1";
    private static final String WORKSPACE_ID = "ws-1";
    private static final Set<String> STUDIO_FEATURES = Set.of("CLIENT_PORTAL", "WHITE_LABEL");

    @Mock private ProfileRepository profileRepository;
    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private EntitlementsService entitlementsService;

    private AgencyBrandServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AgencyBrandServiceImpl(profileRepository, workspaceRepository, entitlementsService);
        when(profileRepository.findById(PROFILE_ID)).thenReturn(Optional.of(Profile.builder().id(PROFILE_ID)
                .name("Blue Fox Studio").logoUrl("https://cdn.example/logo.png")
                .settings(Map.of("portalAccent", "#ff6600", "portalShowAgencyBranding", false)).build()));
    }

    /** Một {@link Entitlements} tối thiểu cho luật: công tắc tổng, trạng thái, bộ cờ của gói. */
    private static Entitlements ent(boolean enforced, EntitlementStatus status, Set<String> features) {
        boolean hasSub = status != EntitlementStatus.LOCKED || !features.isEmpty();
        return new Entitlements(PROFILE_ID, hasSub, hasSub ? "sub-1" : null, PROFILE_ID,
                features.isEmpty() ? null : PlanCode.STUDIO, status, false, status != EntitlementStatus.ACTIVE,
                enforced, null, features, 3, 0L, 5, 10, 1, null, null, null, null, null);
    }

    private boolean whiteLabelWith(Entitlements ent) {
        when(entitlementsService.getEntitlements(PROFILE_ID)).thenReturn(ent);
        return service.forProfile(PROFILE_ID).whiteLabel();
    }

    @Test
    void beforeEnforcementEveryAgencyIsWhiteLabelledEvenWithoutASubscription() {
        assertThat(whiteLabelWith(ent(false, EntitlementStatus.LOCKED, Set.of()))).isTrue();
    }

    @Test
    void enforcedActiveOrTrialPlanWithTheFlagIsWhiteLabelled() {
        assertThat(whiteLabelWith(ent(true, EntitlementStatus.ACTIVE, STUDIO_FEATURES))).isTrue();
    }

    /** GRACE = chỉ-đọc nhưng vẫn giữ quyền của gói (requireFeature không chặn GRACE). */
    @Test
    void enforcedGraceKeepsTheWhiteLabel() {
        assertThat(whiteLabelWith(ent(true, EntitlementStatus.GRACE, STUDIO_FEATURES))).isTrue();
    }

    @Test
    void enforcedLockedOrNoSubscriptionShowsTheProductMark() {
        assertThat(whiteLabelWith(ent(true, EntitlementStatus.LOCKED, Set.of()))).isFalse();
    }

    /** Một gói tương lai không có cờ (hôm nay cả 3 gói đều có) ⇒ không white-label sau mốc cưỡng chế. */
    @Test
    void enforcedPlanWithoutTheFlagShowsTheProductMark() {
        assertThat(whiteLabelWith(ent(true, EntitlementStatus.ACTIVE, Set.of("CLIENT_PORTAL")))).isFalse();
    }

    @Test
    void brandCarriesTheAgencysOwnPortalLook() {
        when(entitlementsService.getEntitlements(PROFILE_ID)).thenReturn(ent(false, EntitlementStatus.LOCKED, Set.of()));
        AgencyBrand brand = service.forProfile(PROFILE_ID);
        assertThat(brand.agencyName()).isEqualTo("Blue Fox Studio");
        assertThat(brand.logoUrl()).isEqualTo("https://cdn.example/logo.png");
        assertThat(brand.accent()).isEqualTo("#ff6600");
        assertThat(brand.showAgencyBranding()).isFalse();
        assertThat(brand.toMailBrand().agencyName()).isEqualTo("Blue Fox Studio");
    }

    @Test
    void forWorkspaceResolvesTheWorkspacesProfile() {
        when(workspaceRepository.findById(WORKSPACE_ID))
                .thenReturn(Optional.of(Workspace.builder().id(WORKSPACE_ID).profileId(PROFILE_ID).build()));
        when(entitlementsService.getEntitlements(PROFILE_ID)).thenReturn(ent(false, EntitlementStatus.LOCKED, Set.of()));
        assertThat(service.forWorkspace(WORKSPACE_ID).agencyName()).isEqualTo("Blue Fox Studio");
    }

    /** Không tra được agency ⇒ thương hiệu sản phẩm, và KHÔNG hỏi billing với profileId null. */
    @Test
    void unknownAgencyFallsBackToTheProductBrand() {
        when(workspaceRepository.findById("ws-personal"))
                .thenReturn(Optional.of(Workspace.builder().id("ws-personal").profileId(null).build()));
        assertThat(service.forWorkspace("ws-personal")).isEqualTo(AgencyBrand.unknown());
        assertThat(service.forWorkspace("ws-missing")).isEqualTo(AgencyBrand.unknown());
        assertThat(service.forProfile("profile-gone")).isEqualTo(AgencyBrand.unknown());
        verify(entitlementsService, never()).getEntitlements(null);
    }
}
