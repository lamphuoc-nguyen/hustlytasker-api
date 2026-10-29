package xyz.hustlytasker.billing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.service.ShareLinkAdminService;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.review.dto.request.InitiateUploadRequest;
import xyz.hustlytasker.review.service.ReviewUploadService;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * N82 (đợt rà SQL 2026-10-29, checklist E2) — bốn cổng trần đếm rồi mới insert, không khoá: hai lượt song song cùng
 * đếm trước khi lượt kia commit, nên cả hai cùng qua ở mức trần − 1.
 *
 * <p>Không dùng barrier "chạy cùng lúc": cửa sổ đua quá hẹp, lượt đỏ không tất định. Thay vào đó lượt 1 chạy trọn
 * đường ghi trong một transaction rồi GIỮ transaction mở; lượt 2 bắt đầu sau khi lượt 1 đã ghi. Không có khoá ⇒ lượt 2
 * đếm khi lượt 1 chưa commit và qua ngay. Có khoá của E3 ⇒ lượt 2 chờ khoá tới khi lượt 1 commit, rồi đếm thấy dòng
 * mới và bị chặn.
 */
class QuotaCountThenInsertRaceIntegrationTest extends AbstractIntegrationTest {

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";
    /** Lượt 1 giữ transaction tối đa chừng này để lượt 2 kịp chạy tới (hoặc kẹt ở) khoá. */
    private static final long HOLD_MS = 2_000;

    @Autowired BillingProperties properties;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkspaceInvitationService workspaceInvitationService;
    @Autowired InvoiceService invoiceService;
    @Autowired ShareLinkAdminService shareLinkAdminService;
    @Autowired ReviewUploadService reviewUploadService;

    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired WorkspaceInvitationRepository workspaceInvitationRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository memberRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired ClientShareLinkRepository clientShareLinkRepository;
    @Autowired InvoiceRepository invoiceRepository;
    @Autowired BillingProfileRepository billingProfileRepository;

    private String originalEnforcement;

    @BeforeEach
    void enforce() {
        originalEnforcement = properties.getEnforcementStart();
        properties.setEnforcementStart(ENFORCED_SINCE);
    }

    @AfterEach
    void restore() {
        properties.setEnforcementStart(originalEnforcement);
    }

    @Test
    void seat_twoInvitationsAcceptedAtCapMinusOne_onlyOneConsumesTheLastSeat() throws Exception {
        Tenant t = tenant("n82_seat");
        PlanSubscription s = seed(t.profile, PlanCode.STUDIO);
        s.setOverrideSeats(2); // owner giữ 1 ghế ⇒ còn đúng 1
        s.setOverrideNote("N82: còn 1 ghế");
        subscriptionRepository.save(s);
        User a = newUser("n82_seat_a");
        User b = newUser("n82_seat_b");
        WorkspaceInvitation invA = newInvitation(t, a);
        WorkspaceInvitation invB = newInvitation(t, b);

        Throwable[] r = holdOpenThenRace(
                () -> workspaceInvitationService.acceptInvitation(a.getId(), invA.getId()),
                () -> workspaceInvitationService.acceptInvitation(b.getId(), invB.getId()));

        assertOneWinner(r, ErrorCode.BILLING_SEAT_CAP_EXCEEDED);
        long seats = profileAccessRepository.findByProfileIdAndRoleIn(t.profile.getId(),
                java.util.Set.of(ProfileRole.OWNER, ProfileRole.ADMIN, ProfileRole.USER)).size();
        assertEquals(2, seats, "đúng 2 ghế: owner + một người nhận lời mời");
    }

    @Test
    void invoice_twoCreatedWithOneSlotLeft_onlyOneIsIssued() throws Exception {
        Tenant t = tenant("n82_invoice");
        seed(t.profile, PlanCode.STUDIO); // Studio: 5 hoá đơn/tháng
        Client existing = newClient(t, "inv0");
        for (int i = 0; i < 4; i++) {
            newInvoice(t, existing);
        }
        Client c1 = newClient(t, "inv1");
        Client c2 = newClient(t, "inv2");
        String billingProfileId = billingProfileRepository.save(BillingProfile.builder().profileName("Default")
                .beneficiaryName("N82 LLC").bankName("Bank").accountNumber("1").currency("USD")
                .profileId(t.profile.getId()).build()).getId();

        Throwable[] r = holdOpenThenRace(
                () -> invoiceService.createInvoiceRecord(t.owner.getId(), t.ws(), freeLineInvoice(c1, billingProfileId)),
                () -> invoiceService.createInvoiceRecord(t.owner.getId(), t.ws(), freeLineInvoice(c2, billingProfileId)));

        assertOneWinner(r, ErrorCode.BILLING_INVOICE_QUOTA_EXCEEDED);
        assertEquals(5, jdbc.queryForObject("SELECT count(*) FROM \"Invoice\" WHERE \"workspaceId\" = ? AND status <> 'DRAFT'",
                Integer.class, t.ws()), "đúng 5 hoá đơn trong tháng");
    }

    @Test
    void portalClient_twoLinksForTwoClientsWithOneSlotLeft_onlyOneIsCreated() throws Exception {
        Tenant t = tenant("n82_portal");
        seed(t.profile, PlanCode.STUDIO); // Studio: 10 khách portal
        for (int i = 0; i < 9; i++) {
            newShareLink(t, newClient(t, "p" + i));
        }
        Client c1 = newClient(t, "p9a");
        Client c2 = newClient(t, "p9b");

        Throwable[] r = holdOpenThenRace(
                () -> shareLinkAdminService.createClientShareLink(t.owner.getId(), t.ws(), c1.getId()),
                () -> shareLinkAdminService.createClientShareLink(t.owner.getId(), t.ws(), c2.getId()));

        assertOneWinner(r, ErrorCode.BILLING_PORTAL_CLIENT_QUOTA_EXCEEDED);
        assertEquals(10, jdbc.queryForObject("SELECT count(DISTINCT \"clientId\") FROM \"ClientShareLink\" "
                + "WHERE \"profileId\" = ? AND \"revokedAt\" IS NULL", Integer.class, t.profile.getId()));
    }

    @Test
    void storage_twoReviewUploadsWithRoomForOne_onlyOneIsInitiated() throws Exception {
        Tenant t = tenant("n82_storage");
        PlanSubscription s = seed(t.profile, PlanCode.STUDIO);
        s.setOverrideStorageBytes(10L);
        s.setOverrideNote("N82: 10 byte");
        subscriptionRepository.save(s);

        Throwable[] r = holdOpenThenRace(
                () -> reviewUploadService.initiateUpload(t.owner.getId(), upload(t, "a.mp4", 6L), "n82-a-" + UUID.randomUUID(), false),
                () -> reviewUploadService.initiateUpload(t.owner.getId(), upload(t, "b.mp4", 6L), "n82-b-" + UUID.randomUUID(), false));

        assertOneWinner(r, ErrorCode.BILLING_STORAGE_CAP_EXCEEDED);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM \"ReviewVersion\" WHERE \"workspaceId\" = ?",
                Integer.class, t.ws()), "đúng một version giữ chỗ");
    }

    // ---- race harness -------------------------------------------------------------------------------------

    /**
     * Lượt 1 chạy {@code first} trong một transaction rồi giữ transaction mở tới khi lượt 2 xong (hoặc {@link #HOLD_MS}).
     * Lượt 2 chạy {@code second} (tự mở transaction của service) sau khi lượt 1 đã ghi. Trả về lỗi của từng lượt,
     * {@code null} = thành công.
     */
    private Throwable[] holdOpenThenRace(Runnable first, Runnable second) throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch firstWrote = new CountDownLatch(1);
        CountDownLatch secondDone = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Throwable> fa = pool.submit(() -> attempt(() -> tx.executeWithoutResult(status -> {
                try {
                    first.run();
                } finally {
                    firstWrote.countDown();
                }
                try {
                    secondDone.await(HOLD_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            })));
            Future<Throwable> fb = pool.submit(() -> {
                firstWrote.await(30, TimeUnit.SECONDS);
                try {
                    return attempt(second);
                } finally {
                    secondDone.countDown();
                }
            });
            return new Throwable[]{fa.get(60, TimeUnit.SECONDS), fb.get(60, TimeUnit.SECONDS)};
        } finally {
            pool.shutdownNow();
        }
    }

    private static Throwable attempt(Runnable call) {
        try {
            call.run();
            return null;
        } catch (Throwable e) {
            return e;
        }
    }

    private static void assertOneWinner(Throwable[] results, ErrorCode loserCode) {
        assertNull(results[0], () -> "lượt giữ transaction phải thắng, nhận " + results[0]);
        Throwable loser = results[1];
        assertInstanceOf(AppException.class, loser, () -> "lượt sau phải bị chặn bởi " + loserCode
                + ", nhận " + (loser == null ? "thành công" : loser) + " — kết quả: " + Arrays.toString(results));
        assertEquals(loserCode, ((AppException) loser).getErrorCode());
    }

    // ---- fixtures -----------------------------------------------------------------------------------------

    private record Tenant(User owner, Profile profile, Workspace workspace) {
        String ws() {
            return workspace.getId();
        }
    }

    private Tenant tenant(String tag) {
        User owner = newUser(tag);
        Profile profile = profileRepository.save(Profile.builder().name("N82_" + tag + "_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + tag + "_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        return new Tenant(owner, profile, ws);
    }

    private User newUser(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private PlanSubscription seed(Profile owner, PlanCode plan) {
        LocalDateTime periodEnd = LocalDateTime.now().plusDays(20);
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(owner.getId()).planCode(plan).status(SubscriptionStatus.ACTIVE).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(periodEnd.minusMonths(1)).currentPeriodEnd(periodEnd).build());
        memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(s.getId()).profileId(owner.getId()).addedAt(LocalDateTime.now()).build());
        return s;
    }

    private WorkspaceInvitation newInvitation(Tenant t, User invitee) {
        return workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(t.ws()).invitedUserId(invitee.getId()).invitedById(t.owner.getId()).role(WorkspaceRole.MEMBER)
                .token(UUID.randomUUID().toString()).status(InvitationStatus.PENDING).expiresAt(LocalDateTime.now().plusDays(1)).build());
    }

    private Client newClient(Tenant t, String name) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID()).profileId(t.profile.getId()).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private void newShareLink(Tenant t, Client client) {
        clientShareLinkRepository.save(ClientShareLink.builder().tokenHash(PortalTokenHasher.hash(UUID.randomUUID().toString()))
                .clientId(client.getId()).profileId(t.profile.getId()).createdAt(LocalDateTime.now()).build());
    }

    private void newInvoice(Tenant t, Client client) {
        invoiceRepository.save(Invoice.builder().invoiceNumber("INV-" + UUID.randomUUID()).clientId(client.getId()).createdBy(t.owner.getId())
                .issueDate(LocalDateTime.now()).subtotalAmount(BigDecimal.TEN).depositDeducted(BigDecimal.ZERO).taxPercent(BigDecimal.ZERO)
                .taxAmount(BigDecimal.ZERO).totalDue(BigDecimal.TEN).billingSnapshot("{}").status(InvoiceStatus.SENT)
                .workspaceId(t.ws()).profileId(t.profile.getId()).build());
    }

    private static CreateInvoiceRequest freeLineInvoice(Client client, String billingProfileId) {
        return CreateInvoiceRequest.builder().clientId(client.getId()).billingProfileId(billingProfileId)
                .requestedDepositDeduction(BigDecimal.ZERO)
                .items(List.of(CreateInvoiceRequest.LineItem.builder().description("N82").quantity(1)
                        .unitPrice(BigDecimal.TEN).build()))
                .build();
    }

    private static InitiateUploadRequest upload(Tenant t, String fileName, long sizeBytes) {
        return InitiateUploadRequest.builder().workspaceId(t.ws()).fileName(fileName).mimeType("video/mp4").sizeBytes(sizeBytes).build();
    }
}
