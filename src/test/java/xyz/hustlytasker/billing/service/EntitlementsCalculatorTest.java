package xyz.hustlytasker.billing.service;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F17 Giai đoạn F — phép dẫn xuất THUẦN (A2 → §4, khuôn legacy {@code derive.ts}), không DB, không Spring.
 * Mỗi test ghim MỘT câu của javadoc {@link EntitlementsCalculator}: thứ tự ưu tiên ACTIVE/GRACE/LOCKED, override là
 * trần THAY THẾ, trần dung lượng đọc theo {@code (plan, status)} khi TRIALING (D3.2), và công tắc tổng
 * {@code enforcement-start} với quy tắc fail-open khi gõ sai.
 */
class EntitlementsCalculatorTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 9, 12, 0);
    private static final String ENFORCED = "2026-01-01T00:00:00";
    private static final String NOT_YET = "2099-01-01T00:00:00";
    private static final int GRACE_DAYS = 30;

    // ---- không có gói ---------------------------------------------------------------------------------

    @Test
    void noSubscriptionIsLockedWithZeroCapsAndNoFeatures() {
        Entitlements e = derive(null, null, ENFORCED);
        assertEquals(EntitlementStatus.LOCKED, e.status());
        assertFalse(e.hasSubscription());
        assertTrue(e.readOnly());
        assertTrue(e.writeBlocked());
        assertTrue(e.features().isEmpty());
        assertEquals(0, e.seatLimit());
        assertEquals(0L, e.storageLimitBytes());
        assertNull(e.planCode());
    }

    @Test
    void pendingSubscriptionThatNeverActivatedIsLockedNotGrace() {
        PlanSubscription sub = sub(SubscriptionStatus.PENDING);
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(EntitlementStatus.LOCKED, e.status(), "chưa từng có mốc hiệu lực thì không có gì để ân hạn");
        assertTrue(e.hasSubscription());
    }

    // ---- ACTIVE ---------------------------------------------------------------------------------------

    @Test
    void trialingBeforeTrialEndIsActiveAndUsesTheTrialStorageCap() {
        PlanSubscription sub = sub(SubscriptionStatus.TRIALING);
        sub.setTrialEndsAt(NOW.plusDays(5));
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(EntitlementStatus.ACTIVE, e.status());
        assertTrue(e.trialing());
        assertFalse(e.writeBlocked());
        assertEquals(100L, e.storageLimitBytes(), "D3.2: TRIALING đọc trần theo (plan, status), không theo plan");
        assertEquals(5, e.daysLeft());
        assertEquals(NOW.plusDays(5), e.effectiveEnd());
    }

    @Test
    void activeInsidePaidPeriodUsesThePlanStorageCapAndFeatures() {
        PlanSubscription sub = paid(SubscriptionStatus.ACTIVE, NOW.plusDays(10));
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(EntitlementStatus.ACTIVE, e.status());
        assertFalse(e.trialing());
        assertEquals(1000L, e.storageLimitBytes());
        assertTrue(e.hasFeature("FINANCE_SUITE"));
        assertEquals(PlanCode.AGENCY, e.planCode());
    }

    @Test
    void pastDueKeepsRightsUntilThePaidPeriodEnds() {
        // D9: Paddle đang retry — khách chỉ nhận thông báo, không mất quyền tới hết kỳ đã trả.
        Entitlements e = derive(paid(SubscriptionStatus.PAST_DUE, NOW.plusDays(3)), agency(), ENFORCED);
        assertEquals(EntitlementStatus.ACTIVE, e.status());
        assertFalse(e.writeBlocked());
    }

    @Test
    void canceledKeepsRightsUntilThePaidPeriodEndsThenGoesToGrace() {
        PlanSubscription sub = paid(SubscriptionStatus.CANCELED, NOW.plusDays(1));
        assertEquals(EntitlementStatus.ACTIVE, derive(sub, agency(), ENFORCED).status(), "huỷ cuối kỳ: dùng nốt kỳ đã trả");
        sub.setCurrentPeriodEnd(NOW.minusDays(1));
        assertEquals(EntitlementStatus.GRACE, derive(sub, agency(), ENFORCED).status());
    }

    @Test
    void seatLimitIsMinOfCapAndIncludedPlusPurchased() {
        PlanSubscription sub = paid(SubscriptionStatus.ACTIVE, NOW.plusDays(10));
        sub.setPurchasedSeats(3);
        assertEquals(18, derive(sub, agency(), ENFORCED).seatLimit(), "15 + 3 = 18 ≤ cap 25");
        sub.setPurchasedSeats(40);
        assertEquals(25, derive(sub, agency(), ENFORCED).seatLimit(), "vượt cap thì trần là cap");
    }

    // ---- override ---------------------------------------------------------------------------------------

    @Test
    void overrideReplacesTheCapInsteadOfAddingToIt() {
        PlanSubscription sub = paid(SubscriptionStatus.ACTIVE, NOW.plusDays(10));
        sub.setPurchasedSeats(3);
        sub.setOverrideSeats(2);
        sub.setOverrideStorageBytes(7L);
        sub.setOverrideNote("test");
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(2, e.seatLimit(), "override THAY THẾ 15+3, không cộng thêm");
        assertEquals(7L, e.storageLimitBytes());
    }

    @Test
    void overrideAloneKeepsAnExpiredSubscriptionActiveUntilOverrideUntil() {
        PlanSubscription sub = paid(SubscriptionStatus.EXPIRED, NOW.minusDays(40));
        sub.setOverrideSeats(50);
        sub.setOverrideNote("khách VIP");
        sub.setOverrideUntil(NOW.plusDays(2));
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(EntitlementStatus.ACTIVE, e.status());
        assertEquals(NOW.plusDays(2), e.effectiveEnd());
        assertEquals(50, e.seatLimit());
    }

    @Test
    void permanentOverrideHasNoEffectiveEnd() {
        PlanSubscription sub = paid(SubscriptionStatus.EXPIRED, NOW.minusDays(40));
        sub.setOverrideSeats(50);
        sub.setOverrideNote("vĩnh viễn");
        sub.setOverrideUntil(null);
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(EntitlementStatus.ACTIVE, e.status());
        assertNull(e.effectiveEnd());
        assertNull(e.daysLeft());
    }

    @Test
    void anExpiredOverrideNoLongerGrantsAnythingAndTheCapFallsBackToThePlan() {
        PlanSubscription sub = paid(SubscriptionStatus.ACTIVE, NOW.plusDays(10));
        sub.setOverrideSeats(50);
        sub.setOverrideNote("hết hạn");
        sub.setOverrideUntil(NOW.minusMinutes(1));
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(EntitlementStatus.ACTIVE, e.status(), "vẫn ACTIVE nhờ kỳ đã trả, không nhờ override");
        assertEquals(15, e.seatLimit(), "override đã hết hạn thì trần quay về gói — cột còn đó không có nghĩa là còn hiệu lực");
        assertEquals(1000L, e.storageLimitBytes());
        assertEquals(NOW.plusDays(10), e.effectiveEnd(), "effectiveEnd không còn tính mốc override đã qua");

        sub.setCurrentPeriodEnd(NOW.minusDays(1));
        assertEquals(EntitlementStatus.GRACE, derive(sub, agency(), ENFORCED).status(),
                "override hết hạn không giữ được thuê bao đã hết kỳ");
    }

    // ---- GRACE / LOCKED ---------------------------------------------------------------------------------

    @Test
    void expiredWithinGraceDaysIsReadOnlyButStillSeesTheOldPlanFeatures() {
        PlanSubscription sub = paid(SubscriptionStatus.EXPIRED, NOW.minusDays(10));
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(EntitlementStatus.GRACE, e.status());
        assertTrue(e.readOnly());
        assertTrue(e.writeBlocked());
        assertTrue(e.hasFeature("FINANCE_SUITE"), "D6: GRACE vẫn THẤY mọi tính năng gói cũ");
        assertEquals(NOW.minusDays(10).plusDays(GRACE_DAYS), e.graceEndsAt());
        assertEquals(0, e.daysLeft());
    }

    @Test
    void graceEndsAtColumnWinsOverTheComputedGraceWindow() {
        PlanSubscription sub = paid(SubscriptionStatus.EXPIRED, NOW.minusDays(10));
        sub.setGraceEndsAt(NOW.minusDays(1));
        assertEquals(EntitlementStatus.LOCKED, derive(sub, agency(), ENFORCED).status(),
                "cron đã ghi graceEndsAt sớm hơn ⇒ theo cột");
    }

    @Test
    void pastGraceIsLockedWithNoFeatures() {
        PlanSubscription sub = paid(SubscriptionStatus.EXPIRED, NOW.minusDays(GRACE_DAYS + 1));
        Entitlements e = derive(sub, agency(), ENFORCED);
        assertEquals(EntitlementStatus.LOCKED, e.status());
        assertTrue(e.features().isEmpty());
        assertTrue(e.hasSubscription());
    }

    @Test
    void trialThatEndedIsGraceBeforeCronRuns() {
        // Sweep chậm một giờ không được khoá ai sớm, nhưng cũng không được cho ghi tiếp.
        PlanSubscription sub = sub(SubscriptionStatus.TRIALING);
        sub.setTrialEndsAt(NOW.minusHours(1));
        assertEquals(EntitlementStatus.GRACE, derive(sub, agency(), ENFORCED).status());
    }

    // ---- công tắc tổng ----------------------------------------------------------------------------------

    @Test
    void beforeEnforcementStartNothingIsBlockedButTheFlagIsReported() {
        Entitlements e = derive(null, null, NOT_YET);
        assertEquals(EntitlementStatus.LOCKED, e.status(), "trạng thái dẫn xuất KHÔNG đổi");
        assertTrue(e.readOnly());
        assertFalse(e.enforced());
        assertFalse(e.writeBlocked(), "gate đọc writeBlocked(), không đọc readOnly()");
        assertEquals(LocalDateTime.parse(NOT_YET), e.enforcementStart(), "UI cần mốc để hiện banner đếm ngược");
    }

    @Test
    void blankEnforcementStartMeansNotEnforced() {
        assertFalse(derive(null, null, "").enforced());
        assertFalse(derive(null, null, null).enforced());
        assertFalse(derive(null, null, "   ").enforced());
    }

    @Test
    void enforcementStartExactlyNowIsEnforced() {
        assertTrue(derive(null, null, NOW.toString()).enforced());
    }

    @Test
    void aMistypedEnforcementStartFailsOpen() {
        Entitlements e = derive(null, null, "2026-13-45T99:00:00");
        assertFalse(e.enforced(), "một lỗi chính tả không được khoá nhầm cả hệ thống");
        assertNull(e.enforcementStart());
        assertFalse(e.writeBlocked());
        assertFalse(derive(null, null, "next tuesday").enforced());
    }

    @Test
    void enforcementStartWithTrailingWhitespaceStillParses() {
        assertTrue(derive(null, null, " " + ENFORCED + " ").enforced());
    }

    // ---- BG3/BG4: hai cột gói mà trước 2026-09-15 không ai đọc ------------------------------------------------

    @Test
    void activePlanExposesVideoQualityAndRetentionDays() {
        Entitlements e = derive(paid(SubscriptionStatus.ACTIVE, NOW.plusDays(10)), agency(), ENFORCED);
        assertEquals("HD_1080P", e.videoQuality());
        assertEquals(90, e.retentionDays());
    }

    @Test
    void graceStillCarriesThePlanVideoQualityAndRetention() {
        // D-BG-1: GRACE đã trả tiền kỳ đó — chất lượng/cửa sổ vẫn theo gói, chỉ ghi bị khoá.
        Entitlements e = derive(paid(SubscriptionStatus.ACTIVE, NOW.minusDays(5)), agency(), ENFORCED);
        assertEquals(EntitlementStatus.GRACE, e.status());
        assertEquals("HD_1080P", e.videoQuality());
        assertEquals(90, e.retentionDays());
    }

    @Test
    void noPlanLeavesVideoQualityAndRetentionNull() {
        // BG-2 / D-BG-6: không có gói ⇒ null, người gọi tự áp mặc định (Mux basic+1080p; thùng rác 30 ngày).
        Entitlements e = derive(null, null, NOT_YET);
        assertNull(e.videoQuality());
        assertNull(e.retentionDays());
    }

    // ---- fixtures -----------------------------------------------------------------------------------------

    private static Entitlements derive(PlanSubscription sub, Plan plan, String enforcementStart) {
        return EntitlementsCalculator.derive("profile-1", sub, plan, NOW, enforcementStart, GRACE_DAYS);
    }

    private static Plan agency() {
        return Plan.builder()
                .code(PlanCode.AGENCY).label("Agency")
                .seatsIncluded(15).seatCap(25)
                .storageBytes(1000L).trialStorageBytes(100L)
                .trialDays(14)
                .invoicesPerMonth(null).portalClients(null).profilesIncluded(3)
                .videoQuality("HD_1080P").retentionDays(90)
                .features(List.of("VELOX", "FINANCE_SUITE", "CLIENT_PORTAL"))
                .build();
    }

    private static PlanSubscription sub(SubscriptionStatus status) {
        return PlanSubscription.builder()
                .id("sub-1").ownerProfileId("profile-1").planCode(PlanCode.AGENCY).status(status).build();
    }

    private static PlanSubscription paid(SubscriptionStatus status, LocalDateTime periodEnd) {
        PlanSubscription s = sub(status);
        s.setCurrentPeriodStart(periodEnd.minusMonths(1));
        s.setCurrentPeriodEnd(periodEnd);
        return s;
    }
}
