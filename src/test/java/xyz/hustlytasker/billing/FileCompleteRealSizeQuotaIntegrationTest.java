package xyz.hustlytasker.billing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.hq.dto.request.InitiateHqFileRequest;
import xyz.hustlytasker.hq.repository.HqItemFileRepository;
import xyz.hustlytasker.hq.service.HqItemService;
import xyz.hustlytasker.review.dto.request.InitiateTaskProjectFileRequest;
import xyz.hustlytasker.review.repository.TaskProjectFileRepository;
import xyz.hustlytasker.review.service.TaskProjectFileService;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * N83 (đợt rà SQL 2026-10-29, checklist F3) — HQ file và task project file chỉ kiểm trần dung lượng với kích thước KHAI ở
 * initiate; {@code complete} ghi kích thước thật mà không kiểm lại ⇒ khai 1 byte, PUT 50 byte là lách trần. Dòng PENDING không
 * giữ chỗ, nên hai upload khai đúng cũng cùng qua initiate; chỉ {@code complete} (dưới khoá trần của N82) chặn được.
 *
 * <p>Mọi kiểm "sau" đọc lại bằng {@code jdbc} sau khi transaction của {@code complete} đã đóng: dòng {@code FAILED} phải
 * commit được dù {@code complete} ném lỗi (F5).
 */
class FileCompleteRealSizeQuotaIntegrationTest extends AbstractIntegrationTest {

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";
    private static final long HOLD_MS = 2_000;

    @Autowired BillingProperties properties;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired FakeR2Storage fakeR2Storage;
    @Autowired QuotaService quotaService;
    @Autowired HqItemService hqItemService;
    @Autowired HqItemFileRepository hqFileRepository;
    @Autowired TaskProjectFileService taskProjectFileService;
    @Autowired TaskProjectFileRepository projectFileRepository;

    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository memberRepository;
    @Autowired TaskRepository taskRepository;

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

    // ---- HQ file -----------------------------------------------------------------------------------------

    @Test
    void hq_declaredOneByte_realObjectOverTheCap_isRefusedDeletedAndFailed() throws Exception {
        Agency a = agency("n83_hq_over", 10L);
        String itemId = hqItem(a);
        String fileId = hqItemService.initiateFile(a.owner.getId(), a.profile.getId(), itemId, hqRequest("big.pdf", 1L)).fileId();
        String key = hqFileRepository.findById(fileId).orElseThrow().getR2Key();
        fakeR2Storage.putForTest(key, new byte[50], "application/pdf");

        assertCap(() -> hqItemService.completeFile(a.owner.getId(), a.profile.getId(), fileId));

        assertFalse(fakeR2Storage.exists(key), "object vượt trần phải bị xoá khỏi R2");
        assertEquals("FAILED", status("HqItemFile", fileId), "dòng FAILED phải commit dù complete ném lỗi");
        assertEquals(0L, used(a), "usage không đổi");
    }

    @Test
    void hq_realSizeWithinTheCap_isReadyWithTheRealSize() throws Exception {
        Agency a = agency("n83_hq_ok", 100L);
        String itemId = hqItem(a);
        String fileId = hqItemService.initiateFile(a.owner.getId(), a.profile.getId(), itemId, hqRequest("ok.pdf", 1L)).fileId();
        fakeR2Storage.putForTest(hqFileRepository.findById(fileId).orElseThrow().getR2Key(), new byte[50], "application/pdf");

        assertEquals(50L, hqItemService.completeFile(a.owner.getId(), a.profile.getId(), fileId).sizeBytes());

        assertEquals("READY", status("HqItemFile", fileId));
        assertEquals(50L, used(a));
    }

    @Test
    void hq_completeAgainOnAFailedRow_staysFailedEvenAfterAnotherPut() throws Exception {
        Agency a = agency("n83_hq_retry", 10L);
        String itemId = hqItem(a);
        String fileId = hqItemService.initiateFile(a.owner.getId(), a.profile.getId(), itemId, hqRequest("big.pdf", 1L)).fileId();
        String key = hqFileRepository.findById(fileId).orElseThrow().getR2Key();
        fakeR2Storage.putForTest(key, new byte[50], "application/pdf");
        assertCap(() -> hqItemService.completeFile(a.owner.getId(), a.profile.getId(), fileId));

        // N104: the PUT ticket is still alive — a smaller re-PUT must not bring the FAILED row back.
        fakeR2Storage.putForTest(key, new byte[5], "application/pdf");
        AppException again = assertThrows(AppException.class,
                () -> hqItemService.completeFile(a.owner.getId(), a.profile.getId(), fileId));
        assertEquals(ErrorCode.HQ_FILE_NOT_UPLOADED, again.getErrorCode());
        assertEquals("FAILED", status("HqItemFile", fileId));
        assertEquals(0L, used(a));
    }

    @Test
    void hq_twoCompletesWithRoomForOne_oneReadyOneFailedWithItsObjectDeleted() throws Exception {
        Agency a = agency("n83_hq_race", 100L);
        String itemId = hqItem(a);
        String first = hqItemService.initiateFile(a.owner.getId(), a.profile.getId(), itemId, hqRequest("a.pdf", 60L)).fileId();
        String second = hqItemService.initiateFile(a.owner.getId(), a.profile.getId(), itemId, hqRequest("b.pdf", 60L)).fileId();
        String secondKey = hqFileRepository.findById(second).orElseThrow().getR2Key();
        fakeR2Storage.putForTest(hqFileRepository.findById(first).orElseThrow().getR2Key(), new byte[60], "application/pdf");
        fakeR2Storage.putForTest(secondKey, new byte[60], "application/pdf");

        Throwable[] r = holdOpenThenRace(
                () -> hqItemService.completeFile(a.owner.getId(), a.profile.getId(), first),
                () -> hqItemService.completeFile(a.owner.getId(), a.profile.getId(), second));

        assertOneWinner(r);
        assertEquals("READY", status("HqItemFile", first));
        assertEquals("FAILED", status("HqItemFile", second));
        assertFalse(fakeR2Storage.exists(secondKey), "object của lượt thua bị xoá");
        assertEquals(60L, used(a));
    }

    // ---- task project file -------------------------------------------------------------------------------

    @Test
    void project_declaredOneByte_realObjectOverTheCap_isRefusedDeletedAndFailed() {
        Agency a = agency("n83_pf_over", 10L);
        Task task = task(a);
        String fileId = taskProjectFileService.initiate(a.owner.getId(), task.getId(), projectRequest("big.prproj", 1L)).fileId();
        String key = projectFileRepository.findById(fileId).orElseThrow().getR2Key();
        fakeR2Storage.putForTest(key, new byte[50], "application/octet-stream");

        assertCap(() -> taskProjectFileService.complete(a.owner.getId(), task.getId(), fileId));

        assertFalse(fakeR2Storage.exists(key), "object vượt trần phải bị xoá khỏi R2");
        assertEquals("FAILED", status("TaskProjectFile", fileId), "dòng FAILED phải commit dù complete ném lỗi");
        assertEquals(0L, used(a));
    }

    @Test
    void project_realSizeWithinTheCap_isReadyWithTheRealSize() {
        Agency a = agency("n83_pf_ok", 100L);
        Task task = task(a);
        String fileId = taskProjectFileService.initiate(a.owner.getId(), task.getId(), projectRequest("ok.prproj", 1L)).fileId();
        fakeR2Storage.putForTest(projectFileRepository.findById(fileId).orElseThrow().getR2Key(), new byte[50], "application/octet-stream");

        taskProjectFileService.complete(a.owner.getId(), task.getId(), fileId);

        assertEquals("READY", status("TaskProjectFile", fileId));
        assertEquals(50L, jdbc.queryForObject("SELECT \"sizeBytes\" FROM \"TaskProjectFile\" WHERE id = ?", Long.class, fileId));
        assertEquals(50L, used(a));
    }

    @Test
    void project_completeAgainOnAFailedRow_staysFailedEvenAfterAnotherPut() {
        Agency a = agency("n83_pf_retry", 10L);
        Task task = task(a);
        String fileId = taskProjectFileService.initiate(a.owner.getId(), task.getId(), projectRequest("big.prproj", 1L)).fileId();
        String key = projectFileRepository.findById(fileId).orElseThrow().getR2Key();
        fakeR2Storage.putForTest(key, new byte[50], "application/octet-stream");
        assertCap(() -> taskProjectFileService.complete(a.owner.getId(), task.getId(), fileId));

        fakeR2Storage.putForTest(key, new byte[5], "application/octet-stream");
        AppException again = assertThrows(AppException.class,
                () -> taskProjectFileService.complete(a.owner.getId(), task.getId(), fileId));
        assertEquals(ErrorCode.TASK_PROJECT_FILE_NOT_UPLOADED, again.getErrorCode());
        assertEquals("FAILED", status("TaskProjectFile", fileId));
        assertEquals(0L, used(a));
    }

    @Test
    void project_twoCompletesWithRoomForOne_oneReadyOneFailedWithItsObjectDeleted() throws Exception {
        Agency a = agency("n83_pf_race", 100L);
        Task task = task(a);
        String first = taskProjectFileService.initiate(a.owner.getId(), task.getId(), projectRequest("a.prproj", 60L)).fileId();
        String second = taskProjectFileService.initiate(a.owner.getId(), task.getId(), projectRequest("b.prproj", 60L)).fileId();
        String secondKey = projectFileRepository.findById(second).orElseThrow().getR2Key();
        fakeR2Storage.putForTest(projectFileRepository.findById(first).orElseThrow().getR2Key(), new byte[60], "application/octet-stream");
        fakeR2Storage.putForTest(secondKey, new byte[60], "application/octet-stream");

        Throwable[] r = holdOpenThenRace(
                () -> taskProjectFileService.complete(a.owner.getId(), task.getId(), first),
                () -> taskProjectFileService.complete(a.owner.getId(), task.getId(), second));

        assertOneWinner(r);
        assertEquals("READY", status("TaskProjectFile", first));
        assertEquals("FAILED", status("TaskProjectFile", second));
        assertFalse(fakeR2Storage.exists(secondKey), "object của lượt thua bị xoá");
        assertEquals(60L, used(a));
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private static void assertCap(org.junit.jupiter.api.function.Executable call) {
        assertEquals(ErrorCode.BILLING_STORAGE_CAP_EXCEEDED, assertThrows(AppException.class, call).getErrorCode());
    }

    private String status(String table, String id) {
        return jdbc.queryForObject("SELECT status FROM \"" + table + "\" WHERE id = ?", String.class, id);
    }

    private long used(Agency a) {
        return quotaService.getUsage(a.profile.getId()).storageUsedBytes();
    }

    /** Same harness as {@link QuotaCountThenInsertRaceIntegrationTest}: the first call's transaction stays open. */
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

    private static void assertOneWinner(Throwable[] results) {
        assertNull(results[0], () -> "lượt giữ transaction phải thắng, nhận " + results[0]);
        assertInstanceOf(AppException.class, results[1], () -> "lượt sau phải bị chặn, kết quả: " + Arrays.toString(results));
        assertEquals(ErrorCode.BILLING_STORAGE_CAP_EXCEEDED, ((AppException) results[1]).getErrorCode());
    }

    private record Agency(User owner, Profile profile, Workspace workspace) {
    }

    /** Owner + workspace + STUDIO plan with a storage override of {@code storageBytes}. */
    private Agency agency(String tag, long storageBytes) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User owner = userRepository.save(User.builder().username(name).email(name + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        Profile profile = profileRepository.save(Profile.builder().name("N83_" + name).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + name).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        LocalDateTime end = LocalDateTime.now().plusDays(20);
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder().ownerProfileId(profile.getId()).planCode(PlanCode.STUDIO)
                .status(SubscriptionStatus.ACTIVE).billingInterval(BillingInterval.MONTH).currentPeriodStart(end.minusMonths(1))
                .currentPeriodEnd(end).overrideStorageBytes(storageBytes).overrideNote("N83 test").build());
        memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(s.getId()).profileId(profile.getId()).addedAt(LocalDateTime.now()).build());
        return new Agency(owner, profile, ws);
    }

    private String hqItem(Agency a) throws Exception {
        String auth = "Bearer " + jwtUtil.generateAccessToken(a.owner.getId(), a.owner.getRole().name(), a.owner.getSessionVersion());
        String base = "/api/v1/profiles/" + a.profile.getId() + "/hq";
        String boardId = idOf(mockMvc.perform(post(base + "/boards").with(csrf()).header("Authorization", auth)
                .contentType("application/json").content("{\"name\":\"N83 board\"}")));
        String stageId = com.jayway.jsonpath.JsonPath.read(mockMvc.perform(get(base + "/boards/" + boardId + "/content")
                .header("Authorization", auth)).andReturn().getResponse().getContentAsString(), "$.data.stages[0].id");
        return idOf(mockMvc.perform(post(base + "/boards/" + boardId + "/items").with(csrf()).header("Authorization", auth)
                .contentType("application/json").content("{\"stageId\":\"" + stageId + "\",\"title\":\"N83 item\"}")));
    }

    private static String idOf(ResultActions result) throws Exception {
        String body = result.andReturn().getResponse().getContentAsString();
        assertTrue(body.contains("\"id\""), body);
        return com.jayway.jsonpath.JsonPath.read(body, "$.data.id");
    }

    private Task task(Agency a) {
        return taskRepository.save(Task.builder().title("N83_" + UUID.randomUUID()).workspaceId(a.workspace.getId())
                .profileId(a.profile.getId()).status(TaskStatusCatalog.ASSIGNED).isArchived(false).version(0).build());
    }

    private static InitiateHqFileRequest hqRequest(String fileName, long sizeBytes) {
        return new InitiateHqFileRequest(fileName, "application/pdf", sizeBytes);
    }

    private static InitiateTaskProjectFileRequest projectRequest(String fileName, long sizeBytes) {
        return new InitiateTaskProjectFileRequest(fileName, "application/octet-stream", sizeBytes);
    }
}
