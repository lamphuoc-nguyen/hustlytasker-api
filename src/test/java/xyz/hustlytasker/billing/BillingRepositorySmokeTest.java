package xyz.hustlytasker.billing;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanRedemptionCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanRedemptionCodeRepository;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.repository.ProfileRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F17 Giai đoạn B — smoke của tầng dữ liệu, trước khi có service nào (khuôn {@code NotificationRepositorySmokeTest}).
 * Mệnh đề: (1) seed {@code Plan} của V17 đọc được đúng số legacy, gồm {@code jsonb} → {@code List<String>};
 * (2) câu JPQL đi qua pool ({@code findByMemberProfileId}) resolve cả chủ gói lẫn thành viên; (3) CAS
 * {@code consumeOneUse} chỉ thắng đúng {@code maxUses} lần; (4) hai CHECK/UNIQUE của V17 chặn thật —
 * override không note, và một profile ở hai pool.
 */
@SpringBootTest
@Testcontainers
class BillingRepositorySmokeTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    @Autowired PlanRepository planRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository memberRepository;
    @Autowired PlanRedemptionCodeRepository codeRepository;
    @Autowired ProfileRepository profileRepository;

    @Test
    void theSeededCatalogHasExactlyThreePlansWithTheLegacyNumbers() {
        List<Plan> plans = planRepository.findAllByOrderBySortOrderAsc();
        assertEquals(List.of(PlanCode.STUDIO, PlanCode.AGENCY, PlanCode.SCALE),
                plans.stream().map(Plan::getCode).toList());

        Plan studio = plans.get(0);
        assertEquals(0, studio.getMonthlyVnd().compareTo(new java.math.BigDecimal("990000")));
        assertEquals(0, studio.getExtraSeatVnd().compareTo(new java.math.BigDecimal("165000")));
        assertEquals(5, studio.getSeatsIncluded());
        assertEquals(10, studio.getSeatCap());
        assertEquals(250_000_000_000L, studio.getStorageBytes());
        assertEquals(100_000_000_000L, studio.getTrialStorageBytes());
        assertEquals(5, studio.getInvoicesPerMonth());
        assertEquals(10, studio.getPortalClients());
        assertEquals(1, studio.getProfilesIncluded());
        assertTrue(studio.hasFeature("VELOX"));
        assertTrue(studio.hasFeature("WHITE_LABEL"));
        assertFalse(studio.hasFeature("FINANCE_SUITE"), "Studio KHÔNG có 5 tính năng Agency — §2.5");

        Plan agency = plans.get(1);
        assertNull(agency.getInvoicesPerMonth(), "null = không giới hạn, không phải 0/-1");
        assertNull(agency.getPortalClients());
        assertEquals(3, agency.getProfilesIncluded());
        assertTrue(agency.hasFeature("FINANCE_SUITE"));
        assertEquals(13, agency.getFeatures().size());

        assertEquals(3_000_000_000_000L, plans.get(2).getStorageBytes());
        assertEquals(5, plans.get(2).getProfilesIncluded());
    }

    @Test
    void aSubscriptionResolvesThroughThePoolForOwnerAndMemberAlike() {
        Profile owner = newProfile();
        Profile member = newProfile();
        Profile outsider = newProfile();

        PlanSubscription sub = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(owner.getId()).planCode(PlanCode.AGENCY)
                .status(SubscriptionStatus.TRIALING).billingInterval(BillingInterval.MONTH)
                .trialEndsAt(LocalDateTime.now().plusDays(14)).build());
        memberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(sub.getId()).profileId(owner.getId()).addedAt(LocalDateTime.now()).build());
        memberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(sub.getId()).profileId(member.getId()).addedAt(LocalDateTime.now()).build());

        assertEquals(sub.getId(), subscriptionRepository.findByMemberProfileId(owner.getId()).orElseThrow().getId());
        assertEquals(sub.getId(), subscriptionRepository.findByMemberProfileId(member.getId()).orElseThrow().getId());
        assertTrue(subscriptionRepository.findByMemberProfileId(outsider.getId()).isEmpty());
        assertEquals(2, memberRepository.countBySubscriptionId(sub.getId()));
        assertEquals(sub.getId(), subscriptionRepository.findByOwnerProfileId(owner.getId()).orElseThrow().getId());
        assertTrue(subscriptionRepository.findByOwnerProfileId(member.getId()).isEmpty(),
                "thành viên pool KHÔNG phải chủ gói — luồng quản trị gói chỉ chủ mới thấy");

        // UNIQUE profileId: một profile ở đúng một pool — gắn member vào một gói thứ hai phải vỡ.
        PlanSubscription other = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(outsider.getId()).planCode(PlanCode.STUDIO).build());
        assertThrows(DataIntegrityViolationException.class, () -> memberRepository.saveAndFlush(
                PlanSubscriptionMember.builder().subscriptionId(other.getId()).profileId(member.getId())
                        .addedAt(LocalDateTime.now()).build()));
    }

    @Test
    void anOverrideWithoutANoteIsRejectedByTheDatabase() {
        Profile owner = newProfile();
        assertThrows(DataIntegrityViolationException.class, () -> subscriptionRepository.saveAndFlush(
                PlanSubscription.builder().ownerProfileId(owner.getId()).planCode(PlanCode.SCALE)
                        .overrideSeats(99).build()),
                "CHECK plan_subscription_override_needs_note — một ngoại lệ không ghi lý do thì 6 tháng sau không ai dám gỡ");
    }

    @Test
    void consumingACodeIsACompareAndSwapThatWinsExactlyMaxUsesTimes() {
        PlanRedemptionCode code = codeRepository.save(PlanRedemptionCode.builder()
                .code("TESTCODE" + UUID.randomUUID().toString().substring(0, 6).toUpperCase().replace('0', 'Z'))
                .planCode(PlanCode.AGENCY).durationDays(30).maxUses(2).note("smoke")
                .createdById("tester").createdAt(LocalDateTime.now()).build());

        assertEquals(1, codeRepository.consumeOneUse(code.getId()));
        assertEquals(1, codeRepository.consumeOneUse(code.getId()));
        assertEquals(0, codeRepository.consumeOneUse(code.getId()), "lượt thứ 3 vượt maxUses=2 phải thua");
        assertEquals(2, codeRepository.findById(code.getId()).orElseThrow().getUsedCount());

        // Thu hồi ⇒ CAS thua ngay cả khi còn lượt.
        PlanRedemptionCode revoked = codeRepository.save(PlanRedemptionCode.builder()
                .code("REVOKED" + UUID.randomUUID().toString().substring(0, 6).toUpperCase().replace('0', 'Z'))
                .planCode(PlanCode.STUDIO).durationDays(7).maxUses(5).note("smoke")
                .revokedAt(LocalDateTime.now()).createdById("tester").createdAt(LocalDateTime.now()).build());
        assertEquals(0, codeRepository.consumeOneUse(revoked.getId()));
    }

    private Profile newProfile() {
        return profileRepository.save(Profile.builder().name("F17_" + UUID.randomUUID()).build());
    }
}
