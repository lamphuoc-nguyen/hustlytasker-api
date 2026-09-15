package xyz.hustlytasker.billing.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.service.impl.EntitlementsServiceImpl;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BG4 (D-BG-5) — {@code retentionDaysByProfile}: cùng phép dẫn xuất với {@code getEntitlements} (ACTIVE/GRACE có, hết ân hạn
 * không, H24 gói giữ lại thắng), đọc hàng loạt thay vì N câu. Không DB, không Spring.
 */
class EntitlementsServiceImplTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 15, 3, 40);

    private PlanSubscriptionRepository subscriptions;
    private PlanSubscriptionMemberRepository members;
    private EntitlementsServiceImpl service;

    @BeforeEach
    void setUp() {
        subscriptions = mock(PlanSubscriptionRepository.class);
        PlanRepository plans = mock(PlanRepository.class);
        members = mock(PlanSubscriptionMemberRepository.class);
        when(plans.findAll()).thenReturn(List.of(plan(PlanCode.STUDIO, 30), plan(PlanCode.AGENCY, 90), plan(PlanCode.SCALE, 365)));
        BillingProperties properties = new BillingProperties(); // enforcement-start rỗng: cửa sổ không phụ thuộc mốc thu phí
        Clock clock = Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        service = new EntitlementsServiceImpl(subscriptions, plans, members, properties, clock);
    }

    @Test
    void activeScaleProfileGetsThreeHundredSixtyFiveDays() {
        given(member("p1", "s1"), paid("s1", PlanCode.SCALE, NOW.plusDays(10)));

        assertEquals(Map.of("p1", 365), service.retentionDaysByProfile());
    }

    @Test
    void graceStillCarriesThePlanWindow() {
        // Hết kỳ 5 ngày, còn trong 30 ngày ân hạn — khách đã trả tiền kỳ đó, cửa sổ vẫn theo gói (D-BG-1 cùng logic).
        given(member("p1", "s1"), paid("s1", PlanCode.AGENCY, NOW.minusDays(5)));

        assertEquals(Map.of("p1", 90), service.retentionDaysByProfile());
    }

    @Test
    void aProfileWhoseGraceHasPassedIsAbsentSoTheDefaultWindowApplies() {
        given(member("p1", "s1"), paid("s1", PlanCode.SCALE, NOW.minusDays(60)));

        assertTrue(service.retentionDaysByProfile().isEmpty(), "LOCKED ⇒ không có gói hiệu lực ⇒ người gọi áp mặc định");
    }

    @Test
    void retainedHigherPlanWinsUntilEffectivePlanFrom() {
        // H24: Paddle đã đổi planCode sang AGENCY, nhưng kỳ SCALE đã trả còn hiệu lực tới effectivePlanFrom.
        PlanSubscription sub = paid("s1", PlanCode.AGENCY, NOW.plusDays(20));
        sub.setRetainedPlanCode(PlanCode.SCALE);
        sub.setEffectivePlanFrom(NOW.plusDays(5));
        given(member("p1", "s1"), sub);

        assertEquals(Map.of("p1", 365), service.retentionDaysByProfile());
    }

    @Test
    void everyMemberOfAPoolSharesTheOwnersWindow() {
        when(members.findAllForRetentionSweep()).thenReturn(List.of(member("owner", "s1"), member("guest", "s1")));
        when(subscriptions.findAllByIdIn(anyCollection())).thenReturn(List.of(paid("s1", PlanCode.SCALE, NOW.plusDays(10))));

        assertEquals(Map.of("owner", 365, "guest", 365), service.retentionDaysByProfile());
    }

    @Test
    void noSubscribedProfileMeansAnEmptyMapWithoutASecondQuery() {
        when(members.findAllForRetentionSweep()).thenReturn(List.of());

        assertTrue(service.retentionDaysByProfile().isEmpty());
        verify(subscriptions, never()).findAllByIdIn(anyCollection());
    }

    @Test
    void aMemberWhoseSubscriptionRowIsMissingIsSkippedNotCrashed() {
        when(members.findAllForRetentionSweep()).thenReturn(List.of(member("p1", "s-gone")));
        when(subscriptions.findAllByIdIn(anyCollection())).thenReturn(List.of());

        assertFalse(service.retentionDaysByProfile().containsKey("p1"));
    }

    // ---- fixtures -----------------------------------------------------------------------------------------

    private void given(PlanSubscriptionMember member, PlanSubscription sub) {
        when(members.findAllForRetentionSweep()).thenReturn(List.of(member));
        when(subscriptions.findAllByIdIn(anyCollection())).thenReturn(List.of(sub));
    }

    private static PlanSubscriptionMember member(String profileId, String subscriptionId) {
        return PlanSubscriptionMember.builder().id(profileId + "@" + subscriptionId)
                .profileId(profileId).subscriptionId(subscriptionId).addedAt(NOW.minusDays(1)).build();
    }

    private static PlanSubscription paid(String id, PlanCode code, LocalDateTime periodEnd) {
        return PlanSubscription.builder().id(id).ownerProfileId("owner-" + id).planCode(code)
                .status(SubscriptionStatus.ACTIVE)
                .currentPeriodStart(periodEnd.minusMonths(1)).currentPeriodEnd(periodEnd).build();
    }

    private static Plan plan(PlanCode code, int retentionDays) {
        return Plan.builder().code(code).label(code.name())
                .seatsIncluded(5).seatCap(10).storageBytes(1000L).trialStorageBytes(100L).trialDays(14)
                .profilesIncluded(1).videoQuality("HD_1080P").retentionDays(retentionDays)
                .features(List.of("VELOX")).build();
    }
}
