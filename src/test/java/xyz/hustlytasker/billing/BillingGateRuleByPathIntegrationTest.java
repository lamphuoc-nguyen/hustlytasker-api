package xyz.hustlytasker.billing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import xyz.hustlytasker.analytics.service.impl.AnalyticsCallerGuard;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.billing.service.SubscriptionService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.request.MoveClientRequest;
import xyz.hustlytasker.crm.dto.request.RenameClientRequest;
import xyz.hustlytasker.crm.service.ClientService;
import xyz.hustlytasker.crm.service.ShareLinkAdminService;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.request.RecordPaymentRequest;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.finance.service.PaymentService;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
import xyz.hustlytasker.payroll.export.MonthlyTaskExportService;
import xyz.hustlytasker.analytics.service.AnalyticsService;
import xyz.hustlytasker.analytics.service.LeaderboardService;
import xyz.hustlytasker.availability.dto.request.BatchScheduleExceptionRequest;
import xyz.hustlytasker.availability.dto.request.SaveDailyAvailabilityRequest;
import xyz.hustlytasker.availability.dto.request.UpsertScheduleRuleRequest;
import xyz.hustlytasker.availability.entity.ScheduleExceptionType;
import xyz.hustlytasker.availability.service.AvailabilityService;
import xyz.hustlytasker.finance.dto.request.BillingProfileRequest;
import xyz.hustlytasker.finance.service.BillingProfileService;
import xyz.hustlytasker.integration.service.IntegrationService;
import xyz.hustlytasker.payroll.dto.request.CreatePayrollAdjustmentRequest;
import xyz.hustlytasker.payroll.dto.request.RecordPayrollPaymentRequest;
import xyz.hustlytasker.payroll.service.PayrollAdjustmentService;
import xyz.hustlytasker.payroll.dto.request.UpdateBonusConfigRequest;
import xyz.hustlytasker.payroll.service.BonusConfigService;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.payroll.service.PayrollQueryService;
import xyz.hustlytasker.portal.dto.request.CreateTaskCommentRequest;
import xyz.hustlytasker.portal.dto.request.EditTaskCommentRequest;
import xyz.hustlytasker.portal.entity.TaskComment;
import xyz.hustlytasker.portal.repository.TaskCommentRepository;
import xyz.hustlytasker.portal.service.TaskCommentActionsService;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.dto.request.CreateTagRequest;
import xyz.hustlytasker.task.dto.request.SetTaskTagsRequest;
import xyz.hustlytasker.task.dto.request.UpdateTagRequest;
import xyz.hustlytasker.task.service.TagService;
import xyz.hustlytasker.task.service.TaskMarketplaceService;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.service.ClientRequestActionsService;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.review.dto.request.AddReactionRequest;
import xyz.hustlytasker.review.dto.request.CopyReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.CreateCommentRequest;
import xyz.hustlytasker.review.dto.request.CreateReviewFolderBatchRequest;
import xyz.hustlytasker.review.dto.request.CreateReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.CreateShareLinkRequest;
import xyz.hustlytasker.review.dto.request.EditCommentRequest;
import xyz.hustlytasker.review.dto.request.GroupReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.InitiateCommentAttachmentRequest;
import xyz.hustlytasker.review.dto.request.InitiateUploadRequest;
import xyz.hustlytasker.review.dto.request.MoveReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewAssetRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.RestoreReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemRef;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemType;
import xyz.hustlytasker.review.dto.request.SetAssetStatusRequest;
import xyz.hustlytasker.review.dto.request.StackReviewAssetsRequest;
import xyz.hustlytasker.review.dto.request.UpdateShareLinkRequest;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.ReviewAssetStatusService;
import xyz.hustlytasker.review.service.ReviewExplorerService;
import xyz.hustlytasker.review.service.SharesService;
import xyz.hustlytasker.review.service.ReviewCommentService;
import xyz.hustlytasker.review.service.ReviewTrashService;
import xyz.hustlytasker.review.service.ReviewUploadService;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.request.SaveHookGraphRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.dto.request.CreateWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.request.InviteToWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.request.UpdateProfileSettingsRequest;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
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
import xyz.hustlytasker.tenant.service.ProfileMembershipService;
import xyz.hustlytasker.tenant.service.ProfileService;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.review.entity.CommentAttachment;
import xyz.hustlytasker.review.repository.CommentAttachmentRepository;
import xyz.hustlytasker.finance.dto.request.GenerateInvoicePdfRequest;
import xyz.hustlytasker.finance.service.InvoicePdfService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * F17 Giai đoạn F — <b>ghim TỪNG Ô của bảng rule × path</b> (Giai đoạn E, khuôn G2 của F04). Mỗi ô là một cặp
 * (quy tắc, đường ghi) và một lệnh gọi service THẬT với fixture tối thiểu để tới được guard; assert mã lỗi
 * BILLING_* CỤ THỂ, nên test chỉ xanh khi đúng guard đó nổ ở đúng chỗ đó — "chặn ở một đường, hở ở đường kia"
 * là dạng lỗi chiếm 6/12 finding của vòng F02+F03 và chỉ có bảng này bắt được.
 *
 * <p>Quy ước fixture: một {@link Tenant} = user OWNER của profile + workspace ACTIVE + WorkspaceMember ADMIN.
 * Không gói ⇒ LOCKED (1271); EXPIRED trong 30 ngày ⇒ GRACE (1270); STUDIO ACTIVE ⇒ gate tính năng (1272) và
 * gate trần (1273–1276). Công tắc tổng bật qua setter {@link BillingProperties} và trả lại sau mỗi test.
 *
 * <p>Break-it-first (kỷ luật F04/F16): các ô do Giai đoạn F đóng (task assign/unassign/status/restore/raw-footage,
 * review comment/decision/restore, crm move/rename/reorder/swap/restore, finance void/payment, tenant invite/role/
 * settings/logo) đã được chạy ĐỎ với {@code git stash} trên {@code src/main} trước khi bật guard — xem checklist F.
 */
class BillingGateRuleByPathIntegrationTest extends AbstractIntegrationTest {

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";

    @Autowired BillingProperties properties;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired org.springframework.jdbc.core.JdbcTemplate invoiceDatesJdbc;
    @Autowired QuotaService quotaService;
    @Autowired SubscriptionService subscriptionService;
    @Autowired TaskService taskService;
    @Autowired ReviewUploadService reviewUploadService;
    @Autowired ReviewCommentService reviewCommentService;
    @Autowired TaskSyncService taskSyncService;
    @Autowired ReviewTrashService reviewTrashService;
    @Autowired ReviewExplorerService reviewExplorerService;
    @Autowired ReviewAssetStatusService reviewAssetStatusService;
    @Autowired ClientService clientService;
    @Autowired ShareLinkAdminService shareLinkAdminService;
    @Autowired SharesService sharesService;
    @Autowired InvoiceService invoiceService;
    @Autowired PaymentService paymentService;
    @Autowired PayrollBonusService payrollBonusService;
    @Autowired xyz.hustlytasker.payroll.service.PayrollPeriodService payrollPeriodService;
    @Autowired MonthlyTaskExportService monthlyTaskExportService;
    @Autowired ClientRequestActionsService clientRequestActionsService;
    @Autowired AnalyticsCallerGuard analyticsCallerGuard;
    @Autowired ProfileService profileService;
    @Autowired WorkspaceService workspaceService;
    @Autowired WorkspaceInvitationService workspaceInvitationService;
    @Autowired private xyz.hustlytasker.tenant.service.ProfileInvitationService profileInvitationService;
    // AF Giai đoạn A2 (2026-09-13)
    @Autowired AnalyticsService analyticsService;
    @Autowired LeaderboardService leaderboardService;
    @Autowired PayrollPaymentService payrollPaymentService;
    @Autowired PayrollQueryService payrollQueryService;
    @Autowired PayrollAdjustmentService payrollAdjustmentService;
    @Autowired BonusConfigService bonusConfigService;
    @Autowired TagService tagService;
    @Autowired TaskMarketplaceService taskMarketplaceService;
    @Autowired TaskCommentActionsService taskCommentActionsService;
    @Autowired BillingProfileService billingProfileService;
    @Autowired AvailabilityService availabilityService;
    @Autowired IntegrationService integrationService;
    @Autowired TaskCommentRepository taskCommentRepository;
    // AF Giai đoạn A1.8 / A3 (2026-09-13)
    @Autowired CommentAttachmentRepository commentAttachmentRepository;
    @Autowired InvoicePdfService invoicePdfService;
    @Autowired WorkspaceAccessService workspaceAccessService;
    @Autowired ProfileAccessService profileAccessService;
    // AF Giai đoạn D (2026-09-14)
    @Autowired ProfileMembershipService profileMembershipService;

    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired WorkspaceInvitationRepository workspaceInvitationRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired ReviewFolderRepository folderRepository;
    @Autowired ReviewAssetRepository assetRepository;
    @Autowired ReviewVersionRepository versionRepository;
    @Autowired ReviewCommentRepository commentRepository;
    @Autowired ShareLinkRepository reviewShareLinkRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired ClientShareLinkRepository clientShareLinkRepository;
    @Autowired InvoiceRepository invoiceRepository;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository memberRepository;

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

    // =====================================================================================================
    // Khoá ghi × MỌI đường ghi — LOCKED (không gói) ⇒ 1271
    // =====================================================================================================

    @Test
    void writeLockBlocksEveryTaskWritePathWhenLocked() {
        Tenant t = tenant("rp_task");
        Task task = newTask(t);
        String o = t.owner.getId();
        assertBilling(ErrorCode.BILLING_LOCKED, "task.createTask", () ->
                taskService.createTask(o, t.ws(), CreateTaskRequest.builder().title("t").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.createTaskBatch", () ->
                taskService.createTaskBatch(o, t.ws(), CreateTaskBatchRequest.builder()
                        .rows(List.of(CreateTaskBatchRequest.Row.builder().title("t").build())).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.updateTask", () ->
                taskService.updateTask(o, task.getId(), UpdateTaskRequest.builder().title("x").version(0).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.assignTask", () ->
                taskService.assignTask(o, task.getId(), AssignTaskRequest.builder().assigneeId(o).version(0).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.unassignTask", () ->
                taskService.unassignTask(o, task.getId(), 0));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.updateTaskStatus", () ->
                taskService.updateTaskStatus(o, task.getId(), UpdateTaskStatusRequest.builder()
                        .status(TaskStatusCatalog.IN_PROGRESS).version(0).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.restoreCancelledTask", () ->
                taskService.restoreCancelledTask(o, task.getId(), 0));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.saveRawFootage", () ->
                taskService.saveRawFootage(o, task.getId(), SaveHookGraphRequest.builder()
                        .manualGraph(Map.of("nodes", List.of(Map.of("id", "n1")))).build()));
    }

    @Test
    void writeLockBlocksEveryReviewWritePathWhenLocked() {
        Tenant t = tenant("rp_review");
        Task task = newTask(t);
        ReviewFolder folder = newFolder(t);
        ReviewAsset asset = newAsset(t, folder, task.getId());
        ReviewVersion version = newVersion(t, asset, 10L);
        String o = t.owner.getId();
        assertBilling(ErrorCode.BILLING_LOCKED, "review.initiateUpload", () ->
                reviewUploadService.initiateUpload(o, uploadRequest(t, 10L), "k-" + UUID.randomUUID(), false));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.createComment", () ->
                reviewCommentService.createComment(o, version.getId(), CreateCommentRequest.builder().body("hi").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.approveAndSendToClient", () ->
                taskSyncService.approveAndSendToClient(o, asset.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.confirmFixDone", () ->
                taskSyncService.confirmFixDone(o, asset.getId()));
        ReviewAsset trashed = trash(t, folder, 10L);
        assertBilling(ErrorCode.BILLING_LOCKED, "review.restoreItems", () ->
                reviewTrashService.restoreItems(o, restoreRequest(t, trashed)));
    }

    /**
     * RV J1 ({@code OPEN_ITEMS} N36) — mọi đường ghi nhân viên RV thêm từ Giai đoạn C tới H, từng ô ❌ của bảng luật × đường đi
     * J1. Cổng đứng sau bước tra IDOR/quyền của từng method, nên fixture phải vừa đủ để tới đó: ungroup kiểm "gốc / thư mục hệ
     * thống" và stack tra asset nguồn TRƯỚC cổng; C1/C5 cần asset gắn task.
     */
    @Test
    void writeLockBlocksEveryReviewWritePathAddedByRvWhenLocked() {
        Tenant t = tenant("rp_rv");
        Task task = newTask(t);
        ReviewFolder folder = newFolder(t);
        ReviewFolder child = newChildFolder(t, folder);
        ReviewAsset asset = newAsset(t, folder, task.getId());
        ReviewAsset other = newAsset(t, folder, null);
        ReviewVersion version = newVersion(t, asset, 10L);
        ReviewComment comment = newStaffComment(t, version);
        ShareLink share = newReviewShareLink(t);
        String o = t.owner.getId();

        // G + H — File Explorer
        assertBilling(ErrorCode.BILLING_LOCKED, "review.createFolder", () ->
                reviewExplorerService.createFolder(o, CreateReviewFolderRequest.builder().workspaceId(t.ws()).name("n").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.renameFolder", () ->
                reviewExplorerService.renameFolder(o, child.getId(), RenameReviewFolderRequest.builder().name("m").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.moveItems", () ->
                reviewExplorerService.moveItems(o, MoveReviewItemsRequest.builder().workspaceId(t.ws()).targetFolderId(child.getId())
                        .items(List.of(MoveReviewItemsRequest.Item.builder().type(ReviewTrashItemType.ASSET).id(asset.getId()).build()))
                        .build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.groupItems", () ->
                reviewExplorerService.groupItems(o, GroupReviewItemsRequest.builder().workspaceId(t.ws())
                        .assetIds(List.of(asset.getId(), other.getId())).name("g").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.ungroupFolder", () ->
                reviewExplorerService.ungroupFolder(o, child.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.createFolderBatch", () ->
                reviewExplorerService.createFolderBatch(o, CreateReviewFolderBatchRequest.builder().workspaceId(t.ws())
                        .paths(List.of("a/b")).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.renameAsset", () ->
                reviewExplorerService.renameAsset(o, asset.getId(), RenameReviewAssetRequest.builder().name("x").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.detachVersion", () ->
                reviewExplorerService.detachVersion(o, version.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.stackAssets", () ->
                reviewExplorerService.stackAssets(o, asset.getId(), StackReviewAssetsRequest.builder().sourceAssetId(other.getId()).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.copyItems", () ->
                reviewExplorerService.copyItems(o, CopyReviewItemsRequest.builder().workspaceId(t.ws()).targetFolderId(child.getId())
                        .items(List.of(CopyReviewItemsRequest.Item.builder().type(ReviewTrashItemType.ASSET).id(asset.getId()).build()))
                        .build()));

        // C3 — status asset
        assertBilling(ErrorCode.BILLING_LOCKED, "review.setAssetStatus", () ->
                reviewAssetStatusService.setAssetStatus(o, asset.getId(),
                        SetAssetStatusRequest.builder().statusId(TaskStatusCatalog.IN_PROGRESS).build()));

        // C4 + D4–D6 — comment nhân viên
        assertBilling(ErrorCode.BILLING_LOCKED, "review.initiateAttachment", () ->
                reviewCommentService.initiateAttachment(o, InitiateCommentAttachmentRequest.builder().workspaceId(t.ws())
                        .fileName("a.png").mimeType("image/png").sizeBytes(10L).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.editComment", () ->
                reviewCommentService.editComment(o, comment.getId(), EditCommentRequest.builder().body("x").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.deleteComment", () ->
                reviewCommentService.deleteComment(o, comment.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.resolveComment", () ->
                reviewCommentService.resolveComment(o, comment.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.reopenComment", () ->
                reviewCommentService.reopenComment(o, comment.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.addReaction", () ->
                reviewCommentService.addReaction(o, comment.getId(), AddReactionRequest.builder().emoji("👍").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.removeReaction", () ->
                reviewCommentService.removeReaction(o, comment.getId(), "👍"));

        // C5 + F — share link
        assertBilling(ErrorCode.BILLING_LOCKED, "review.getOrCreateClientBoardForAsset", () ->
                sharesService.getOrCreateClientBoardForAsset(o, asset.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.createShareLink", () ->
                sharesService.createShareLink(o, CreateShareLinkRequest.builder().workspaceId(t.ws())
                        .assetIds(List.of(asset.getId())).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.updateShareLink", () ->
                sharesService.updateShareLink(o, share.getId(), UpdateShareLinkRequest.builder().name("x").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.setShareRevoked", () ->
                sharesService.setShareRevoked(o, share.getId(), true));

        // C1 + C2 — task sync
        assertBilling(ErrorCode.BILLING_LOCKED, "review.markFeedbackDone", () ->
                taskSyncService.markFeedbackDone(o, asset.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.confirmTaskComplete", () ->
                taskSyncService.confirmTaskComplete(o, task.getId()));
    }

    @Test
    void writeLockBlocksEveryCrmWritePathWhenLocked() {
        Tenant t = tenant("rp_crm");
        Client client = newClient(t, "c");
        String o = t.owner.getId();
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.createClient", () ->
                clientService.createClient(o, t.ws(), CreateClientRequest.builder().name("n").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.moveClient", () ->
                clientService.moveClient(o, t.ws(), client.getId(), MoveClientRequest.builder().build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.reorderClients", () ->
                clientService.reorderClients(o, t.ws(), List.of(client.getId())));
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.swapWithParent", () ->
                clientService.swapWithParent(o, t.ws(), client.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.renameClient", () ->
                clientService.renameClient(o, t.ws(), client.getId(), RenameClientRequest.builder().name("m").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.restoreClient", () ->
                clientService.restoreClient(o, t.ws(), client.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.createClientShareLink", () ->
                shareLinkAdminService.createClientShareLink(o, t.ws(), client.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.setClientShareLinkPassphrase", () ->
                shareLinkAdminService.setClientShareLinkPassphrase(o, t.ws(), "link", "passphrase-1"));
    }

    @Test
    void writeLockBlocksEveryFinanceAndPayrollAndPortalWritePathWhenLocked() {
        Tenant t = tenant("rp_money");
        String o = t.owner.getId();
        assertBilling(ErrorCode.BILLING_LOCKED, "finance.createInvoiceRecord", () ->
                invoiceService.createInvoiceRecord(o, t.ws(), invoiceRequest(1)));
        assertBilling(ErrorCode.BILLING_LOCKED, "finance.voidInvoice", () ->
                invoiceService.voidInvoice(o, t.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_LOCKED, "finance.recordPayment", () ->
                paymentService.recordPayment(o, t.ws(), RecordPaymentRequest.builder().clientId(1).amount(BigDecimal.ONE).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "finance.deletePayment", () ->
                paymentService.deletePayment(o, t.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.calculate", () ->
                payrollBonusService.lock(o, t.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_LOCKED, "portal.accept", () ->
                clientRequestActionsService.accept(o, t.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_LOCKED, "analytics.callerIsClient", () ->
                analyticsCallerGuard.callerIsClient(o, t.profile.getId()));
    }

    @Test
    void writeLockBlocksEveryTenantWritePathWhenLocked() {
        Tenant t = tenant("rp_tenant");
        String o = t.owner.getId();
        User other = newUser("rp_tenant_other");
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.createWorkspace", () ->
                profileService.createWorkspace(o, t.profile.getId(), CreateWorkspaceRequest.builder().name("w").build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.inviteToWorkspace", () ->
                workspaceInvitationService.inviteToWorkspace(o, t.ws(), InviteToWorkspaceRequest.builder()
                        .usernameOrEmail(other.getEmail()).role(WorkspaceRole.MEMBER).build()));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.changeMemberRole", () ->
                workspaceService.changeMemberRole(o, t.ws(), o, WorkspaceRole.MEMBER));
        // AF D1 (D-AF-14): đổi tên workspace là đường ghi, cùng ô với đổi role.
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.renameWorkspace", () ->
                workspaceService.renameWorkspace(o, t.ws(), "Đổi tên workspace"));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.changeProfileMemberRole", () ->
                profileMembershipService.changeMemberRole(o, t.profile.getId(), other.getId(), ProfileRole.ADMIN));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.transferProfileOwnership", () ->
                profileMembershipService.transferOwnership(o, t.profile.getId(), other.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.toggleMarketplace(open)", () ->
                workspaceService.toggleMarketplace(o, t.ws(), true));
        UpdateProfileSettingsRequest settings = new UpdateProfileSettingsRequest();
        settings.setName("Đổi tên");
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.updateProfileSettings", () ->
                profileService.updateProfileSettings(o, t.profile.getId(), settings));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.updateProfileLogo", () ->
                profileService.updateProfileLogo(o, t.profile.getId(),
                        new MockMultipartFile("file", "logo.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G'})));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.updateProfileBanner", () ->
                profileService.updateProfileBanner(o, t.profile.getId(),
                        new MockMultipartFile("file", "banner.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G'})));
        // Gỡ người / huỷ lời mời cố ý KHÔNG bị khoá — hạ cấp, giải phóng ghế (ghi ở bảng rule × path).
        assertNotBilling("tenant.removeMember", () -> workspaceService.removeMember(o, t.ws(), other.getId()));
    }

    // =====================================================================================================
    // GRACE — chỉ-đọc (1270), vẫn thấy tính năng — một đường đại diện mỗi module
    // =====================================================================================================

    @Test
    void graceIsReadOnlyOnOneRepresentativePathPerModule() {
        Tenant t = tenant("rp_grace");
        seed(t.profile, PlanCode.AGENCY, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(1));
        Task task = newTask(t);
        Client client = newClient(t, "g");
        ReviewFolder folder = newFolder(t);
        ReviewVersion version = newVersion(t, newAsset(t, folder, task.getId()), 1L);
        String o = t.owner.getId();
        assertBilling(ErrorCode.BILLING_READ_ONLY, "task.createTask", () ->
                taskService.createTask(o, t.ws(), CreateTaskRequest.builder().title("t").build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "task.assignTask", () ->
                taskService.assignTask(o, task.getId(), AssignTaskRequest.builder().assigneeId(o).version(0).build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "review.initiateUpload", () ->
                reviewUploadService.initiateUpload(o, uploadRequest(t, 1L), "k-" + UUID.randomUUID(), false));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "review.createComment", () ->
                reviewCommentService.createComment(o, version.getId(), CreateCommentRequest.builder().body("hi").build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "review.restoreItems", () ->
                reviewTrashService.restoreItems(o, restoreRequest(t, trash(t, folder, 1L))));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "crm.renameClient", () ->
                clientService.renameClient(o, t.ws(), client.getId(), RenameClientRequest.builder().name("m").build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "finance.recordPayment", () ->
                paymentService.recordPayment(o, t.ws(), RecordPaymentRequest.builder().clientId(client.getId()).amount(BigDecimal.ONE).build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "payroll.calculate", () -> payrollBonusService.lock(o, t.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.accept", () ->
                clientRequestActionsService.accept(o, t.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "tenant.createWorkspace", () ->
                profileService.createWorkspace(o, t.profile.getId(), CreateWorkspaceRequest.builder().name("w").build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "tenant.changeMemberRole", () ->
                workspaceService.changeMemberRole(o, t.ws(), o, WorkspaceRole.MEMBER));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "tenant.renameWorkspace", () ->
                workspaceService.renameWorkspace(o, t.ws(), "Đổi tên workspace"));
        // Khoá ghi đứng TRƯỚC mọi kiểm nghiệp vụ (target là chính mình vẫn nhận 1270, không phải 1343).
        assertBilling(ErrorCode.BILLING_READ_ONLY, "tenant.changeProfileMemberRole", () ->
                profileMembershipService.changeMemberRole(o, t.profile.getId(), o, ProfileRole.ADMIN));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "tenant.transferProfileOwnership", () ->
                profileMembershipService.transferOwnership(o, t.profile.getId(), o));
        // D6: GRACE vẫn THẤY tính năng gói cũ — gate tính năng đơn thuần (không phải gate ghi) cho qua.
        assertFalse(analyticsCallerGuard.callerIsClient(o, t.profile.getId()), "ANALYTICS của Agency vẫn xem được khi GRACE");
    }

    // =====================================================================================================
    // Tính năng theo gói — STUDIO ACTIVE thiếu 5 tính năng Agency ⇒ 1272; có VELOX/MARKETPLACE_PUBLISH/… ⇒ qua
    // =====================================================================================================

    @Test
    void featureGatesFollowThePlanOnStudio() {
        Tenant t = tenant("rp_feature");
        seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        String o = t.owner.getId();
        assertBilling(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN, "portal.accept × CLIENT_INTAKE", () ->
                clientRequestActionsService.accept(o, t.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN, "analytics × ANALYTICS", () ->
                analyticsCallerGuard.callerIsClient(o, t.profile.getId()));
        // Studio CÓ các tính năng này — guard phải cho qua (lỗi sau đó, nếu có, không phải BILLING_*).
        assertNotBilling("tenant.toggleMarketplace × MARKETPLACE_PUBLISH", () -> workspaceService.toggleMarketplace(o, t.ws(), true));
        assertNotBilling("task.createTaskBatch × VELOX", () -> taskService.createTaskBatch(o, t.ws(), CreateTaskBatchRequest.builder()
                .rows(List.of(CreateTaskBatchRequest.Row.builder().title("velox").build())).build()));
        assertNotBilling("crm.setClientShareLinkPassphrase × SHARE_LINK_PROTECTION", () ->
                shareLinkAdminService.setClientShareLinkPassphrase(o, t.ws(), "link", "passphrase-1"));
        // RV F1: mật khẩu link /r/ của review đi cùng cổng; cổng đứng TRƯỚC khi tra asset nên id bịa vẫn tới được cổng.
        assertNotBilling("review.createShareLink × SHARE_LINK_PROTECTION", () ->
                sharesService.createShareLink(o, CreateShareLinkRequest.builder().workspaceId(t.ws())
                        .assetIds(List.of(UUID.randomUUID().toString())).password("passphrase-1").build()));
        assertNotBilling("payroll.calculate × PAYROLL_FULL", () -> payrollBonusService.lock(o, t.ws(), UUID.randomUUID().toString()));
        // BG5 (2026-09-15): xuất XLSX là tính năng Agency+ — Studio nhận 1272 (N44 (4) bớt PAYROLL_EXPORT).
        assertBilling(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN, "payroll.exportMonthlyTasks × PAYROLL_EXPORT", () ->
                monthlyTaskExportService.exportMonthlyTasks(o, t.ws(), null, YearMonth.of(2026, 9)));
    }

    // =====================================================================================================
    // Trần — ghế / dung lượng (kể cả TRIALING và restore) / hoá đơn tháng / khách portal / pool
    // =====================================================================================================

    @Test
    void seatCapIsConsumedAtAcceptInvitationNotAtInvite() {
        Tenant t = tenant("rp_seat");
        PlanSubscription s = seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        s.setOverrideSeats(1);
        s.setOverrideNote("1 ghế để test");
        subscriptionRepository.save(s);
        User invited = newUser("rp_seat_invited");
        User invitee = newUser("rp_seat_invitee");
        // Mời KHÔNG tiêu ghế — phải qua (người được mời khác với người accept bên dưới: UNIQUE (workspace, user, status)).
        assertNotBilling("tenant.inviteToWorkspace", () -> workspaceInvitationService.inviteToWorkspace(t.owner.getId(), t.ws(),
                InviteToWorkspaceRequest.builder().usernameOrEmail(invited.getEmail()).role(WorkspaceRole.MEMBER).build()));
        WorkspaceInvitation inv = workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(t.ws()).invitedUserId(invitee.getId()).invitedById(t.owner.getId()).role(WorkspaceRole.MEMBER)
                .token(UUID.randomUUID().toString()).status(InvitationStatus.PENDING).expiresAt(LocalDateTime.now().plusDays(1)).build());
        assertBilling(ErrorCode.BILLING_SEAT_CAP_EXCEEDED, "tenant.acceptInvitation × ghế", () ->
                workspaceInvitationService.acceptInvitation(invitee.getId(), inv.getId()));
        assertEquals(InvitationStatus.PENDING, workspaceInvitationRepository.findById(inv.getId()).orElseThrow().getStatus(),
                "CAS ACCEPTED phải rollback cùng transaction khi guard ném");
        assertTrue(profileAccessRepository.findByUserIdAndProfileId(invitee.getId(), t.profile.getId()).isEmpty());
        // Người ĐÃ có ghế không tiêu thêm — owner tự nhận lời mời khác vẫn qua guard ghế.
        assertBilling(ErrorCode.BILLING_SEAT_CAP_EXCEEDED, "quota.assertCanAddSeat", () -> inTx(() -> quotaService.assertCanAddSeat(t.profile.getId())));
    }

    /** Agency invites (V109): the same rule as a folder invitation, inviting is free and the seat is spent on accept. */
    @Test
    void anAgencyInvitationSpendsItsSeatAtAcceptNotAtInvite() {
        Tenant t = tenant("rp_agency_seat");
        PlanSubscription s = seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        s.setOverrideSeats(1);
        s.setOverrideNote("1 ghế để test");
        subscriptionRepository.save(s);
        User invitee = newUser("rp_agency_seat_invitee");

        String[] invitationId = new String[1];
        assertNotBilling("tenant.inviteToAgency", () -> invitationId[0] = profileInvitationService.invite(t.owner.getId(), t.profile.getId(),
                xyz.hustlytasker.tenant.dto.request.InviteToAgencyRequest.builder().usernameOrEmail(invitee.getEmail()).build()).getInvitationId());
        assertBilling(ErrorCode.BILLING_SEAT_CAP_EXCEEDED, "tenant.acceptAgencyInvitation × ghế", () ->
                profileInvitationService.accept(invitee.getId(), invitationId[0]));
        assertTrue(profileAccessRepository.findByUserIdAndProfileId(invitee.getId(), t.profile.getId()).isEmpty(),
                "CAS ACCEPTED phải rollback cùng transaction khi guard ném");
        assertEquals(1, profileInvitationService.getMyPendingInvitations(invitee.getId()).size(), "the invitation stays open");
    }

    @Test
    void storageCapCoversUploadTrialCeilingAndTrashRestore() {
        Tenant t = tenant("rp_storage");
        PlanSubscription s = seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        ReviewFolder folder = newFolder(t);
        String o = t.owner.getId();

        // Override 1 byte ⇒ upload 2 byte và khôi phục version 2 byte đều vượt. (@Version: reload trước MỖI lần ghi.)
        s = subscriptionRepository.findById(s.getId()).orElseThrow();
        s.setOverrideStorageBytes(1L);
        s.setOverrideNote("1 byte để test");
        subscriptionRepository.save(s);
        assertBilling(ErrorCode.BILLING_STORAGE_CAP_EXCEEDED, "review.initiateUpload × dung lượng", () ->
                reviewUploadService.initiateUpload(o, uploadRequest(t, 2L), "k-" + UUID.randomUUID(), false));
        ReviewAsset trashed = trash(t, folder, 2L);
        assertBilling(ErrorCode.BILLING_STORAGE_CAP_EXCEEDED, "review.restoreItems × dung lượng", () ->
                reviewTrashService.restoreItems(o, restoreRequest(t, trashed)));
        assertTrue(assetRepository.findById(trashed.getId()).orElseThrow().getDeletedAt() != null, "chặn TRƯỚC khi gỡ dấu");
        // Còn chỗ (1 byte) ⇒ khôi phục version 1 byte đi qua guard.
        assertNotBilling("review.restoreItems trong trần", () -> reviewTrashService.restoreItems(o, restoreRequest(t, trash(t, folder, 1L))));

        // D3.2: TRIALING đọc trần 100 GB thay vì 250 GB của Studio.
        s = subscriptionRepository.findById(s.getId()).orElseThrow();
        s.setOverrideStorageBytes(null);
        s.setOverrideNote(null);
        s.setStatus(SubscriptionStatus.TRIALING);
        s.setTrialEndsAt(LocalDateTime.now().plusDays(5));
        subscriptionRepository.save(s);
        long overTrial = 100_000_000_001L;
        assertBilling(ErrorCode.BILLING_STORAGE_CAP_EXCEEDED, "review.initiateUpload × trần TRIALING", () ->
                reviewUploadService.initiateUpload(o, uploadRequest(t, overTrial), "k-" + UUID.randomUUID(), false));
        s = subscriptionRepository.findById(s.getId()).orElseThrow();
        s.setStatus(SubscriptionStatus.ACTIVE);
        subscriptionRepository.save(s);
        inTx(() -> quotaService.assertCanStore(t.profile.getId(), overTrial)); // ACTIVE: cùng số byte nằm trong 250 GB
    }

    @Test
    void monthlyInvoiceCapOnStudioIsFive() {
        Tenant t = tenant("rp_invoice");
        seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        Client client = newClient(t, "inv");
        for (int i = 0; i < 4; i++) {
            newInvoice(t, client, InvoiceStatus.SENT, LocalDateTime.now());
        }
        newInvoice(t, client, InvoiceStatus.DRAFT, LocalDateTime.now());              // DRAFT không đếm
        newInvoice(t, client, InvoiceStatus.SENT, LocalDateTime.now().minusMonths(2)); // tháng khác không đếm
        assertNotBilling("finance.createInvoiceRecord hoá đơn thứ 5", () ->
                invoiceService.createInvoiceRecord(t.owner.getId(), t.ws(), invoiceRequest(client.getId())));
        newInvoice(t, client, InvoiceStatus.SENT, LocalDateTime.now());
        assertBilling(ErrorCode.BILLING_INVOICE_QUOTA_EXCEEDED, "finance.createInvoiceRecord hoá đơn thứ 6", () ->
                invoiceService.createInvoiceRecord(t.owner.getId(), t.ws(), invoiceRequest(client.getId())));
    }

    @Test
    void portalClientCapOnStudioIsTenDistinctClientsWithALiveLink() {
        Tenant t = tenant("rp_portal");
        seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        for (int i = 0; i < 10; i++) {
            Client c = newClient(t, "p" + i);
            newShareLink(t, c, null);
            newShareLink(t, c, null);                       // hai link cùng khách = MỘT khách
        }
        Client revoked = newClient(t, "revoked");
        newShareLink(t, revoked, LocalDateTime.now());      // link đã thu hồi không đếm
        assertBilling(ErrorCode.BILLING_PORTAL_CLIENT_QUOTA_EXCEEDED, "crm.createClientShareLink × khách portal", () ->
                shareLinkAdminService.createClientShareLink(t.owner.getId(), t.ws(), newClient(t, "eleventh").getId()));
    }

    @Test
    void aTrashedProfileStillOccupiesItsPoolSlot() {
        Tenant t = tenant("rp_pool");
        seed(t.profile, PlanCode.AGENCY, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        Profile p2 = ownedProfile(t.owner);
        Profile p3 = ownedProfile(t.owner);
        Profile p4 = ownedProfile(t.owner);
        subscriptionService.addPoolMember(t.owner.getId(), t.profile.getId(), p2.getId());
        subscriptionService.addPoolMember(t.owner.getId(), t.profile.getId(), p3.getId());
        p3.setStatus(ProfileStatus.SOFT_DELETED);
        p3.setDeletedAt(LocalDateTime.now());
        profileRepository.save(p3);
        assertBilling(ErrorCode.BILLING_POOL_FULL, "billing.addPoolMember × profile trong thùng rác vẫn chiếm chỗ", () ->
                subscriptionService.addPoolMember(t.owner.getId(), t.profile.getId(), p4.getId()));
    }

    // =====================================================================================================
    // AF Giai đoạn A1 (OPEN_ITEMS N43 (2)(3)) — lách hạn mức bằng đường đi hợp lệ
    // =====================================================================================================

    /**
     * D-AF-3 — usage chỉ đếm workspace ACTIVE ⇒ bỏ workspace vào thùng rác là "giải phóng" toàn bộ byte và hoá đơn của nó,
     * upload/lập hoá đơn tiếp ở workspace khác, rồi khôi phục ({@code restoreWorkspace}/{@code restoreProfile} không qua cổng
     * quota nào). Byte trong thùng rác vẫn nằm trên R2 thật, nên usage đếm MỌI workspace chưa xoá cứng.
     */
    @Test
    void storageAndInvoiceUsageStillCountAWorkspaceSittingInTheTrash() {
        Tenant t = tenant("rp_trashws");
        PlanSubscription s = seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        s = subscriptionRepository.findById(s.getId()).orElseThrow();
        s.setOverrideStorageBytes(10L);
        s.setOverrideNote("10 byte để test");
        subscriptionRepository.save(s);
        Workspace live = secondWorkspace(t);
        String o = t.owner.getId();

        // 8 byte + 5 hoá đơn SENT nằm ở workspace t; workspace ấy vào thùng rác.
        newVersion(t, newAsset(t, newFolder(t), null), 8L);
        Client client = newClient(t, "trash");
        for (int i = 0; i < 5; i++) {
            newInvoice(t, client, InvoiceStatus.SENT, LocalDateTime.now());
        }
        Workspace trashed = workspaceRepository.findById(t.ws()).orElseThrow();
        trashed.setStatus(WorkspaceStatus.SOFT_DELETED);
        trashed.setDeletedAt(LocalDateTime.now());
        trashed.setHardDeleteAfter(LocalDateTime.now().plusDays(30));
        workspaceRepository.save(trashed);

        assertEquals(8L, quotaService.getUsage(t.profile.getId()).storageUsedBytes(), "byte của workspace trong thùng rác vẫn tính");
        assertEquals(5L, quotaService.getUsage(t.profile.getId()).invoicesThisMonth());
        assertBilling(ErrorCode.BILLING_STORAGE_CAP_EXCEEDED, "review.initiateUpload × byte của workspace trong thùng rác", () ->
                reviewUploadService.initiateUpload(o, InitiateUploadRequest.builder().workspaceId(live.getId()).fileName("clip.mp4")
                        .mimeType("video/mp4").sizeBytes(5L).build(), "k-" + UUID.randomUUID(), false));
        assertBilling(ErrorCode.BILLING_INVOICE_QUOTA_EXCEEDED, "finance.createInvoiceRecord × hoá đơn của workspace trong thùng rác", () ->
                invoiceService.createInvoiceRecord(o, live.getId(), invoiceRequest(client.getId())));

        // SUSPENDED (profile trong thùng rác, C11) cũng là "chưa xoá cứng".
        trashed.setStatus(WorkspaceStatus.SUSPENDED);
        workspaceRepository.save(trashed);
        assertEquals(8L, quotaService.getUsage(t.profile.getId()).storageUsedBytes());
    }

    /**
     * N43 (3) — {@code addPoolMember} chỉ kiểm số slot pool, không đếm lại GHẾ: gắn một profile đông người vào pool là cộng
     * thêm ghế không qua cổng nào. Agency = 15 ghế; owner (1) + 15 USER của profile được gắn = 16.
     */
    @Test
    void addingAProfileToThePoolRecountsSeatsAcrossTheWholePool() {
        Tenant t = tenant("rp_poolseats");
        seed(t.profile, PlanCode.AGENCY, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        Profile crowded = ownedProfile(t.owner);
        List<ProfileAccess> staff = new java.util.ArrayList<>();
        for (int i = 0; i < 15; i++) {
            staff.add(profileAccessRepository.save(ProfileAccess.builder().userId(newUser("seat" + i).getId())
                    .profileId(crowded.getId()).role(ProfileRole.USER).build()));
        }
        String o = t.owner.getId();
        assertBilling(ErrorCode.BILLING_SEAT_CAP_EXCEEDED, "billing.addPoolMember × ghế cả pool sau khi gắn", () ->
                subscriptionService.addPoolMember(o, t.profile.getId(), crowded.getId()));
        assertTrue(memberRepository.findByProfileId(crowded.getId()).isEmpty(), "gắn phải rollback cùng lỗi");

        // 14 + owner = 15 ⇒ vừa trần, đi qua.
        profileAccessRepository.delete(staff.get(0));
        assertNotBilling("billing.addPoolMember vừa trần ghế", () -> subscriptionService.addPoolMember(o, t.profile.getId(), crowded.getId()));
        assertTrue(memberRepository.findByProfileId(crowded.getId()).isPresent());
    }

    // =====================================================================================================
    // AF Giai đoạn A2 (OPEN_ITEMS N44 (1)(2)(3)) — cổng tính năng + khoá ghi phủ chưa đủ
    // =====================================================================================================

    /** N44 (1): chỉ AnalyticsCallerGuard (Tracking/Presence) gate ANALYTICS — các endpoint KPI + 2 endpoint bảng vàng mở cho Studio. */
    @Test
    void analyticsFeatureGatesEveryKpiAndLeaderboardPathOnStudio() {
        Tenant t = tenant("rp_analytics");
        seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        String o = t.owner.getId();
        // Round B (kb-analytics): every report takes an optional periodId (null = the default period).
        assertBilling(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN, "analytics.getAnalyticsData", () -> analyticsService.getAnalyticsData(o, t.ws(), null));
        // Round A2 (owner Q3): getUserErrorDetails / removeErrorLog / getStaffErrorLogsDetail are gone with error logs.
        assertBilling(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN, "analytics.getUserPerformanceScore", () -> analyticsService.getUserPerformanceScore(o, t.ws(), o, null));
        assertBilling(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN, "leaderboard.getLeaderboard", () -> leaderboardService.getLeaderboard(o, t.ws(), null));
        assertBilling(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN, "leaderboard.refresh", () -> leaderboardService.refresh(o, t.ws()));

        // Agency có ANALYTICS ⇒ cùng các đường đi qua gate (lỗi khác, nếu có, không phải BILLING_*).
        Tenant a = tenant("rp_analytics_agency");
        seed(a.profile, PlanCode.AGENCY, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        String ao = a.owner.getId();
        assertNotBilling("analytics.getAnalyticsData × Agency", () -> analyticsService.getAnalyticsData(ao, a.ws(), null));
        assertNotBilling("leaderboard.getLeaderboard × Agency", () -> leaderboardService.getLeaderboard(ao, a.ws(), null));
    }

    /**
     * N44 (2): PAYROLL_FULL chỉ gate calculate. Mọi gói trả phí đều có PAYROLL_FULL nên gate tính năng chỉ nổ khi LOCKED (1271);
     * GRACE: đường ĐỌC (bảng lương, trạng thái khoá kỳ, cấu hình thưởng) vẫn qua — D6 — còn đường GHI ⇒ 1270.
     */
    @Test
    void payrollFullGatesEveryPayrollPathAndWritesAlsoHonourTheWriteLock() {
        Tenant locked = tenant("rp_payroll_locked");
        String lo = locked.owner.getId();
        // Payroll period round A: the money routes name a period — a random one is enough, the plan gate comes before 1603.
        String anyPeriod = UUID.randomUUID().toString();
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.getPeriodDetail", () -> payrollQueryService.getPeriodDetail(lo, locked.ws(), anyPeriod));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.getDiscrepancies", () -> payrollQueryService.getDiscrepancies(lo, locked.ws(), anyPeriod));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.getMyPendingPay", () -> payrollQueryService.getMyPendingPay(lo, locked.ws(), null));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.listPeriods", () -> payrollPeriodService.listPeriods(lo, locked.ws()));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.revertBonus", () -> payrollBonusService.unlock(lo, locked.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.recordPayment", () -> payrollPaymentService.recordPayment(lo, locked.ws(), anyPeriod, recordPayment(lo)));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.revertPayment", () -> payrollPaymentService.revertPayment(lo, locked.ws(), anyPeriod, lo, "reason"));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.createAdjustment", () -> payrollAdjustmentService.createAdjustment(lo, locked.ws(), anyPeriod, adjustment(lo)));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.deleteAdjustment", () -> payrollAdjustmentService.deleteAdjustment(lo, locked.ws(), anyPeriod, anyPeriod));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.getBonusConfig", () -> bonusConfigService.getBonusConfig(lo, locked.profile.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "payroll.updateBonusConfig", () ->
                bonusConfigService.updateBonusConfig(lo, locked.profile.getId(), bonusConfig()));

        Tenant grace = tenant("rp_payroll_grace");
        seed(grace.profile, PlanCode.STUDIO, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(1));
        String go = grace.owner.getId();
        assertNotBilling("payroll.getPeriodDetail × GRACE", () -> payrollQueryService.getPeriodDetail(go, grace.ws(), anyPeriod));
        assertNotBilling("payroll.getDiscrepancies × GRACE", () -> payrollQueryService.getDiscrepancies(go, grace.ws(), anyPeriod));
        assertNotBilling("payroll.getMyPendingPay × GRACE", () -> payrollQueryService.getMyPendingPay(go, grace.ws(), null));
        assertNotBilling("payroll.listPeriods × GRACE", () -> payrollPeriodService.listPeriods(go, grace.ws()));
        assertNotBilling("payroll.getBonusConfig × GRACE", () -> bonusConfigService.getBonusConfig(go, grace.profile.getId()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "payroll.revertBonus × GRACE", () -> payrollBonusService.unlock(go, grace.ws(), UUID.randomUUID().toString()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "payroll.recordPayment × GRACE", () -> payrollPaymentService.recordPayment(go, grace.ws(), anyPeriod, recordPayment(go)));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "payroll.revertPayment × GRACE", () -> payrollPaymentService.revertPayment(go, grace.ws(), anyPeriod, go, "reason"));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "payroll.createAdjustment × GRACE", () -> payrollAdjustmentService.createAdjustment(go, grace.ws(), anyPeriod, adjustment(go)));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "payroll.deleteAdjustment × GRACE", () -> payrollAdjustmentService.deleteAdjustment(go, grace.ws(), anyPeriod, anyPeriod));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "payroll.updateBonusConfig × GRACE", () ->
                bonusConfigService.updateBonusConfig(go, grace.profile.getId(), bonusConfig()));
    }

    /**
     * N44 (3): các đường GHI chưa có assertWriteAllowed — GRACE (chỉ-đọc, 1270) là trạng thái phân biệt được "có gate ghi"
     * với "chỉ có gate tính năng", nên mỗi ô chạy ở GRACE. Fixture vừa đủ để tới guard: gate đứng SAU kiểm quyền/IDOR của
     * từng method và TRƯỚC tra id chi tiết, nên id bịa đi qua được tới cổng.
     */
    @Test
    void writeLockBlocksEveryWritePathTheAuditFoundWhenGraced() {
        Tenant t = tenant("rp_af_grace");
        seed(t.profile, PlanCode.AGENCY, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(1));
        Task task = newTask(t);
        TaskComment comment = newStaffTaskComment(t, task);
        Workspace trashed = secondWorkspace(t);
        trashed.setStatus(WorkspaceStatus.SOFT_DELETED);
        trashed.setDeletedAt(LocalDateTime.now());
        trashed.setHardDeleteAfter(LocalDateTime.now().plusDays(30));
        workspaceRepository.save(trashed);
        String o = t.owner.getId();
        String fake = UUID.randomUUID().toString();

        // tenant
        // (tenant.rollover gone — Roll over was removed in payroll period round A, KE-HOACH-KY-LUONG §2.7 / Q7.)
        assertBilling(ErrorCode.BILLING_READ_ONLY, "tenant.restoreWorkspace", () -> workspaceService.restoreWorkspace(o, trashed.getId()));
        User invitee = newUser("rp_af_invitee");
        WorkspaceInvitation inv = newInvitation(t, invitee);
        assertBilling(ErrorCode.BILLING_READ_ONLY, "tenant.acceptInvitation", () -> workspaceInvitationService.acceptInvitation(invitee.getId(), inv.getId()));
        assertEquals(InvitationStatus.PENDING, workspaceInvitationRepository.findById(inv.getId()).orElseThrow().getStatus(),
                "CAS ACCEPTED phải rollback cùng transaction khi khoá ghi ném");

        // task: tag (4) + marketplace (2)
        assertBilling(ErrorCode.BILLING_READ_ONLY, "task.createTag", () -> tagService.createTag(o, t.ws(), CreateTagRequest.builder().name("t").build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "task.updateTag", () -> tagService.updateTag(o, t.ws(), fake, UpdateTagRequest.builder().name("u").build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "task.deleteTag", () -> tagService.deleteTag(o, t.ws(), fake));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "task.setTaskTags", () ->
                tagService.setTaskTags(o, task.getId(), SetTaskTagsRequest.builder().tagCategoryIds(List.of()).build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "task.claimTask", () -> taskMarketplaceService.claimTask(o, task.getId(), 0));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "task.returnTask", () -> taskMarketplaceService.returnTask(o, task.getId(), 0));

        // portal: comment task nhân viên (7) + từ chối yêu cầu
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.taskComment.create", () ->
                taskCommentActionsService.create(o, task.getId(), CreateTaskCommentRequest.builder().body("hi").build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.taskComment.edit", () ->
                taskCommentActionsService.edit(o, comment.getId(), EditTaskCommentRequest.builder().body("x").build()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.taskComment.delete", () -> taskCommentActionsService.delete(o, comment.getId()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.taskComment.toggleReaction", () -> taskCommentActionsService.toggleReaction(o, comment.getId(), "👍"));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.taskComment.assign", () -> taskCommentActionsService.assign(o, comment.getId(), o));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.taskComment.resolve", () -> taskCommentActionsService.resolve(o, comment.getId()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.taskComment.reopen", () -> taskCommentActionsService.reopen(o, comment.getId()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "portal.reject", () -> clientRequestActionsService.reject(o, t.ws(), fake, "no"));

        // finance: billing profile CRUD
        assertBilling(ErrorCode.BILLING_READ_ONLY, "finance.createBillingProfile", () -> billingProfileService.createBillingProfile(o, t.ws(), billingProfile()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "finance.updateBillingProfile", () -> billingProfileService.updateBillingProfile(o, t.ws(), fake, billingProfile()));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "finance.deleteBillingProfile", () -> billingProfileService.deleteBillingProfile(o, t.ws(), fake));

        // availability (5)
        assertBilling(ErrorCode.BILLING_READ_ONLY, "availability.saveMyDailyAvailability", () ->
                availabilityService.saveMyDailyAvailability(t.ws(), o, new SaveDailyAvailabilityRequest(LocalDateTime.now(), Map.of())));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "availability.upsertScheduleRule", () ->
                availabilityService.upsertScheduleRule(t.ws(), o, new UpsertScheduleRuleRequest(1, "09:00", "17:00", "UTC", true)));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "availability.createBatchScheduleExceptions", () ->
                availabilityService.createBatchScheduleExceptions(t.ws(), o, List.of(
                        new BatchScheduleExceptionRequest(LocalDateTime.now(), "09:00", "10:00", ScheduleExceptionType.BLOCK, null))));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "availability.deleteScheduleRule", () -> availabilityService.deleteScheduleRule(t.ws(), o, fake));
        assertBilling(ErrorCode.BILLING_READ_ONLY, "availability.deleteScheduleException", () -> availabilityService.deleteScheduleException(t.ws(), o, fake));

        // integration
        assertBilling(ErrorCode.BILLING_READ_ONLY, "integration.beginConnect", () -> integrationService.beginConnect(t.ws(), o, "google"));

        // tenant: khôi phục Profile — làm CUỐI vì nó đưa chính profile của tenant vào thùng rác
        Profile p = profileRepository.findById(t.profile.getId()).orElseThrow();
        p.setStatus(ProfileStatus.SOFT_DELETED);
        p.setDeletedAt(LocalDateTime.now());
        p.setHardDeleteAfter(LocalDateTime.now().plusDays(30));
        profileRepository.save(p);
        assertBilling(ErrorCode.BILLING_READ_ONLY, "tenant.restoreProfile", () -> profileService.restoreProfile(o, t.profile.getId()));
        assertEquals(ProfileStatus.SOFT_DELETED, profileRepository.findById(t.profile.getId()).orElseThrow().getStatus(), "chặn TRƯỚC khi gỡ dấu");
    }

    /** N44 (3) đuôi: acceptInvitation ở profile LOCKED phải nói "gói đã khoá" (1271) — kiểm khoá TRƯỚC kiểm ghế. */
    @Test
    void acceptInvitationChecksTheWriteLockBeforeTheSeatCap() {
        Tenant t = tenant("rp_accept_locked");
        User invitee = newUser("rp_accept_invitee");
        WorkspaceInvitation inv = newInvitation(t, invitee);
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.acceptInvitation × LOCKED", () ->
                workspaceInvitationService.acceptInvitation(invitee.getId(), inv.getId()));
        assertTrue(profileAccessRepository.findByUserIdAndProfileId(invitee.getId(), t.profile.getId()).isEmpty());
        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(invitee.getId(), t.ws()).isEmpty());
    }

    // =====================================================================================================
    // AF A1.8 (N29 = (a), chốt 2026-09-13) — ảnh đính kèm comment tính vào trần dung lượng
    // =====================================================================================================

    @Test
    void commentAttachmentBytesCountTowardStorageAndInitiateAttachmentIsGated() {
        Tenant t = tenant("rp_attach_quota");
        PlanSubscription s = seed(t.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        s = subscriptionRepository.findById(s.getId()).orElseThrow();
        s.setOverrideStorageBytes(10L);
        s.setOverrideNote("10 byte để test");
        subscriptionRepository.save(s);
        ReviewVersion version = newVersion(t, newAsset(t, newFolder(t), null), 0L);
        ReviewComment comment = newStaffComment(t, version);
        commentAttachmentRepository.saveAndFlush(CommentAttachment.builder().id(UUID.randomUUID().toString()).commentId(comment.getId())
                .r2Key("review-attach/" + t.ws() + "/" + t.owner.getId() + "/x/final/a.png").fileName("a.png").mimeType("image/png")
                .sizeBytes(8L).createdAt(LocalDateTime.now()).build());
        String o = t.owner.getId();

        assertEquals(8L, quotaService.getUsage(t.profile.getId()).storageUsedBytes(), "byte ảnh đính kèm phải nằm trong usage");
        assertBilling(ErrorCode.BILLING_STORAGE_CAP_EXCEEDED, "review.initiateAttachment × dung lượng", () ->
                reviewCommentService.initiateAttachment(o, InitiateCommentAttachmentRequest.builder().workspaceId(t.ws())
                        .fileName("b.png").mimeType("image/png").sizeBytes(5L).build()));
        assertNotBilling("review.initiateAttachment trong trần", () ->
                reviewCommentService.initiateAttachment(o, InitiateCommentAttachmentRequest.builder().workspaceId(t.ws())
                        .fileName("c.png").mimeType("image/png").sizeBytes(2L).build()));
    }

    // =====================================================================================================
    // AF N49 (Q-AF-6 = (a), chốt 2026-09-13) — khôi phục profile LOCKED-vì-chưa-từng-có-gói phải đi qua
    // =====================================================================================================

    @Test
    void restoreProfileIsBlockedByGraceAndExpiredLockButNotByNeverHavingSubscribed() {
        Tenant never = tenant("rp_restore_never");
        trashProfile(never.profile.getId());
        assertNotBilling("tenant.restoreProfile × LOCKED không gói", () -> profileService.restoreProfile(never.owner.getId(), never.profile.getId()));
        assertEquals(ProfileStatus.ACTIVE, profileRepository.findById(never.profile.getId()).orElseThrow().getStatus());

        Tenant expired = tenant("rp_restore_expired");
        seed(expired.profile, PlanCode.STUDIO, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(40)); // qua 30 ngày GRACE ⇒ LOCKED có gói
        trashProfile(expired.profile.getId());
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.restoreProfile × LOCKED có gói hết hạn", () ->
                profileService.restoreProfile(expired.owner.getId(), expired.profile.getId()));
        assertEquals(ProfileStatus.SOFT_DELETED, profileRepository.findById(expired.profile.getId()).orElseThrow().getStatus());
    }

    // =====================================================================================================
    // AF A3 (N44 (4), D-AF-4, Q-AF-7 = (b)) — LOCKED khoá app phía nhân viên, trừ allowlist; cổng khách/link /r/ vẫn chạy
    // =====================================================================================================

    /**
     * Một tenant KHÔNG có gói ⇒ LOCKED. Mọi đường ĐỌC của nhân viên đi qua 4 guard (WorkspaceAccessService, ProfileAccessService,
     * TaskAccessGuard, ReviewAccessGuard) ⇒ 1271; allowlist (b): trang gói/thanh toán, landing + danh sách workspace (để tới
     * được billing), cây/thư mục/manifest/link tải review và danh sách + PDF hoá đơn (để lấy dữ liệu về), lời mời của tôi.
     * Trước bản vá LOCKED chỉ chặn GHI — mọi ô "1271" dưới đây đỏ.
     */
    @Test
    void lockedProfileBlocksEveryStaffReadExceptTheAllowlist() {
        Tenant t = tenant("rp_locked_reads");
        Task task = newTask(t);
        ReviewFolder folder = newFolder(t);
        ReviewVersion version = newVersion(t, newAsset(t, folder, task.getId()), 10L);
        Client client = newClient(t, "locked");
        String o = t.owner.getId();
        PageRequest page = PageRequest.of(0, 10);

        // bốn guard
        assertBilling(ErrorCode.BILLING_LOCKED, "guard.WorkspaceAccessService.verifyAccess", () -> workspaceAccessService.verifyAccess(o, t.ws(), WorkspaceRole.MEMBER));
        assertBilling(ErrorCode.BILLING_LOCKED, "guard.ProfileAccessService.verifyAccess", () -> profileAccessService.verifyAccess(o, t.profile.getId(), ProfileRole.USER));
        assertNotBilling("guard.WorkspaceAccessService.verifyAccessIgnoringLock", () -> workspaceAccessService.verifyAccessIgnoringLock(o, t.ws(), WorkspaceRole.MEMBER));
        assertNotBilling("guard.ProfileAccessService.verifyAccessIgnoringLock", () -> profileAccessService.verifyAccessIgnoringLock(o, t.profile.getId(), ProfileRole.USER));

        // đường đọc nhân viên ⇒ 1271
        assertBilling(ErrorCode.BILLING_LOCKED, "task.getTasks", () -> taskService.getTasks(o, t.ws(), null, null, page));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.getCancelledTasks", () -> taskService.getCancelledTasks(o, t.ws(), page));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.getTask", () -> taskService.getTask(o, task.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.getMarketplaceTasks", () -> taskMarketplaceService.getMarketplaceTasks(o, t.ws(), page));
        assertBilling(ErrorCode.BILLING_LOCKED, "task.getTagsForUser", () -> tagService.getTagsForUser(o, t.ws()));
        assertBilling(ErrorCode.BILLING_LOCKED, "review.listComments", () -> reviewCommentService.listComments(o, version.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "crm.getClients", () -> clientService.getClients(o, t.ws()));
        assertBilling(ErrorCode.BILLING_LOCKED, "finance.getUnbilledTasks", () -> invoiceService.getUnbilledTasks(o, t.ws(), client.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "availability.getMyAvailabilityWeek", () ->
                availabilityService.getMyAvailabilityWeek(t.ws(), o, LocalDateTime.now(), LocalDateTime.now().plusDays(7)));
        assertBilling(ErrorCode.BILLING_LOCKED, "integration.getIntegrations", () -> integrationService.getIntegrations(t.ws(), o));
        assertBilling(ErrorCode.BILLING_LOCKED, "portal.getTaskActivityFeed", () -> taskCommentActionsService.getTaskActivityFeed(o, task.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.getMembers", () -> workspaceService.getMembers(o, t.ws()));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.getProfileSettings", () -> profileService.getProfileSettings(o, t.profile.getId()));
        assertBilling(ErrorCode.BILLING_LOCKED, "tenant.getProfileMembers", () -> profileService.getProfileMembers(o, t.profile.getId()));

        // allowlist (b) ⇒ không BILLING_*
        assertNotBilling("billing.getEntitlements", () -> subscriptionService.getEntitlements(o, t.profile.getId()));
        assertNotBilling("billing.getUsage", () -> subscriptionService.getUsage(o, t.profile.getId()));
        assertNotBilling("tenant.getLanding", () -> workspaceService.getLanding(o, t.profile.getId()));
        assertNotBilling("tenant.getProfileWorkspaces", () -> profileService.getProfileWorkspaces(o, t.profile.getId()));
        assertNotBilling("tenant.getMyPendingInvitations", () -> workspaceInvitationService.getMyPendingInvitations(o));
        assertNotBilling("review.getTree", () -> reviewExplorerService.getTree(o, t.ws()));
        assertNotBilling("review.getChildren(root)", () -> reviewExplorerService.getChildren(o, "root", t.ws(), null, null, null, 0));
        assertNotBilling("review.getChildren(folder)", () -> reviewExplorerService.getChildren(o, folder.getId(), null, null, null, null, 0));
        assertNotBilling("review.getFolderManifest", () -> reviewExplorerService.getFolderManifest(o, "root", t.ws()));
        assertNotBilling("review.issueVersionDownloadUrl", () -> reviewExplorerService.issueVersionDownloadUrl(o, version.getId()));
        assertNotBilling("finance.getClientInvoices", () -> invoiceService.getClientInvoices(o, t.ws(), client.getId()));
        assertNotBilling("finance.generateInvoicePDF", () -> invoicePdfService.generateInvoicePDF(o, GenerateInvoicePdfRequest.builder()
                .workspaceId(t.ws()).invoiceNumber("INV-1").issueDate(LocalDateTime.now()).dueDate(LocalDateTime.now())
                .subtotal(BigDecimal.TEN).totalDue(BigDecimal.TEN).currency("$").build()));

        // Gói còn sống ⇒ cùng các đường đọc đi qua (guard không chặn nhầm người trả tiền).
        Tenant paid = tenant("rp_paid_reads");
        seed(paid.profile, PlanCode.STUDIO, SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        String po = paid.owner.getId();
        assertNotBilling("task.getTasks × ACTIVE", () -> taskService.getTasks(po, paid.ws(), null, null, page));
        assertNotBilling("tenant.getProfileSettings × ACTIVE", () -> profileService.getProfileSettings(po, paid.profile.getId()));
        // GRACE (chỉ-đọc) vẫn ĐỌC được — khoá app chỉ dành cho LOCKED.
        Tenant grace = tenant("rp_grace_reads");
        seed(grace.profile, PlanCode.STUDIO, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(1));
        assertNotBilling("task.getTasks × GRACE", () -> taskService.getTasks(grace.owner.getId(), grace.ws(), null, null, page));
    }

    // =====================================================================================================
    // Trước enforcement-start: MỌI hàng cho qua
    // =====================================================================================================

    @Test
    void beforeEnforcementStartNoGateThrowsABillingError() {
        properties.setEnforcementStart("");
        Tenant t = tenant("rp_off");
        Task task = newTask(t);
        Client client = newClient(t, "off");
        String o = t.owner.getId();
        assertNotBilling("task.createTask", () -> taskService.createTask(o, t.ws(), CreateTaskRequest.builder().title("t").build()));
        assertNotBilling("task.assignTask", () -> taskService.assignTask(o, task.getId(), AssignTaskRequest.builder().assigneeId(o).version(0).build()));
        assertNotBilling("crm.renameClient", () -> clientService.renameClient(o, t.ws(), client.getId(), RenameClientRequest.builder().name("m").build()));
        assertNotBilling("finance.recordPayment", () -> paymentService.recordPayment(o, t.ws(),
                RecordPaymentRequest.builder().clientId(client.getId()).amount(BigDecimal.ONE).build()));
        assertNotBilling("portal.accept", () -> clientRequestActionsService.accept(o, t.ws(), UUID.randomUUID().toString()));
        assertNotBilling("tenant.changeMemberRole", () -> workspaceService.changeMemberRole(o, t.ws(), o, WorkspaceRole.ADMIN));
        assertNotBilling("tenant.toggleMarketplace", () -> workspaceService.toggleMarketplace(o, t.ws(), true));
        assertFalse(analyticsCallerGuard.callerIsClient(o, t.profile.getId()));
        inTx(() -> quotaService.assertCanAddSeat(t.profile.getId()));
        inTx(() -> quotaService.assertCanStore(t.profile.getId(), Long.MAX_VALUE / 2));
    }

    /** N82: {@code QuotaService.assert*} chỉ chạy trong transaction của caller ({@code MANDATORY}) — gọi thẳng từ test thì mở một. */
    private void inTx(Runnable call) {
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status -> call.run());
    }

    // =====================================================================================================
    // assert helpers
    // =====================================================================================================

    private static void assertBilling(ErrorCode expected, String cell, Executable call) {
        AppException e = assertThrows(AppException.class, call, "ô [" + cell + "] phải bị chặn bởi " + expected);
        assertEquals(expected, e.getErrorCode(), "ô [" + cell + "] chặn bằng mã sai");
    }

    /** Đường đi có thể ném lỗi nghiệp vụ khác (id bịa, thiếu fixture) — chỉ cần KHÔNG phải BILLING_*. */
    private static void assertNotBilling(String cell, Executable call) {
        try {
            call.execute();
        } catch (AppException e) {
            if (e.getErrorCode().name().startsWith("BILLING_")) {
                fail("ô [" + cell + "] không được chặn bởi gate gói, nhưng nhận " + e.getErrorCode());
            }
        } catch (Throwable other) {
            throw new AssertionError("ô [" + cell + "] ném lỗi ngoài dự kiến", other);
        }
    }

    // =====================================================================================================
    // fixtures
    // =====================================================================================================

    private record Tenant(User owner, Profile profile, Workspace workspace) {
        String ws() {
            return workspace.getId();
        }
    }

    private Tenant tenant(String tag) {
        User owner = newUser(tag);
        Profile profile = profileRepository.save(Profile.builder().name("F17F_" + tag + "_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + tag + "_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        return new Tenant(owner, profile, ws);
    }

    private Profile ownedProfile(User owner) {
        Profile p = profileRepository.save(Profile.builder().name("F17F_pool_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(p.getId()).role(ProfileRole.OWNER).build());
        return p;
    }

    private User newUser(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private PlanSubscription seed(Profile owner, PlanCode plan, SubscriptionStatus status, LocalDateTime periodEnd) {
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(owner.getId()).planCode(plan).status(status).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(periodEnd == null ? null : periodEnd.minusMonths(1)).currentPeriodEnd(periodEnd).build());
        memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(s.getId()).profileId(owner.getId()).addedAt(LocalDateTime.now()).build());
        return s;
    }

    private Task newTask(Tenant t) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(t.ws()).profileId(t.profile.getId())
                .status(TaskStatusCatalog.ASSIGNED).isArchived(false).version(0).build());
    }

    private ReviewFolder newFolder(Tenant t) {
        String name = "f_" + UUID.randomUUID();
        return folderRepository.saveAndFlush(ReviewFolder.builder().workspaceId(t.ws()).name(name).path("/" + name).depth(0)
                .createdById(t.owner.getId()).build());
    }

    private ReviewAsset newAsset(Tenant t, ReviewFolder folder, String taskId) {
        return assetRepository.saveAndFlush(ReviewAsset.builder().folderId(folder.getId()).workspaceId(t.ws()).taskId(taskId)
                .name("a_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO).createdById(t.owner.getId()).build());
    }

    private ReviewVersion newVersion(Tenant t, ReviewAsset asset, long sizeBytes) {
        return versionRepository.saveAndFlush(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1).workspaceId(t.ws())
                .fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4").sizeBytes(sizeBytes)
                .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW).uploaderId(t.owner.getId()).build());
    }

    /** Thư mục con thường (không {@code systemKey}) — ungroup từ chối gốc và thư mục hệ thống TRƯỚC cổng. */
    private ReviewFolder newChildFolder(Tenant t, ReviewFolder parent) {
        String name = "c_" + UUID.randomUUID();
        return folderRepository.saveAndFlush(ReviewFolder.builder().workspaceId(t.ws()).parentId(parent.getId()).name(name)
                .path(parent.getPath() + "/" + name).depth(parent.getDepth() + 1).createdById(t.owner.getId()).build());
    }

    private ReviewComment newStaffComment(Tenant t, ReviewVersion version) {
        return commentRepository.saveAndFlush(ReviewComment.builder().versionId(version.getId()).body("c")
                .authorId(t.owner.getId()).build());
    }

    private ShareLink newReviewShareLink(Tenant t) {
        return reviewShareLinkRepository.saveAndFlush(ShareLink.builder().slug("rp-" + UUID.randomUUID()).workspaceId(t.ws())
                .createdById(t.owner.getId()).build());
    }

    /** Một asset + version đã nằm trong thùng rác cùng một mẻ (deleteBatchId). */
    private ReviewAsset trash(Tenant t, ReviewFolder folder, long sizeBytes) {
        ReviewAsset asset = newAsset(t, folder, null);
        ReviewVersion version = newVersion(t, asset, sizeBytes);
        String batch = UUID.randomUUID().toString();
        LocalDateTime at = LocalDateTime.now().minusMinutes(1);
        asset.setDeletedAt(at);
        asset.setDeletedById(t.owner.getId());
        asset.setDeleteBatchId(batch);
        version.setDeletedAt(at);
        version.setDeleteBatchId(batch);
        versionRepository.saveAndFlush(version);
        return assetRepository.saveAndFlush(asset);
    }

    private static RestoreReviewItemsRequest restoreRequest(Tenant t, ReviewAsset asset) {
        return RestoreReviewItemsRequest.builder().workspaceId(t.ws())
                .items(List.of(ReviewTrashItemRef.builder().type(ReviewTrashItemType.ASSET).id(asset.getId()).build())).build();
    }

    private static InitiateUploadRequest uploadRequest(Tenant t, long sizeBytes) {
        return InitiateUploadRequest.builder().workspaceId(t.ws()).fileName("clip.mp4").mimeType("video/mp4").sizeBytes(sizeBytes).build();
    }

    /** Workspace ACTIVE thứ hai cùng profile, owner là OWNER — cho các ô "workspace A vào thùng rác, ghi tiếp ở workspace B". */
    private Workspace secondWorkspace(Tenant t) {
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS2_" + UUID.randomUUID())
                .profileId(t.profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(t.owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        return ws;
    }

    /** Comment task phía nhân viên do owner viết — fixture cho edit/delete/reaction/assign/resolve/reopen tới được cổng. */
    private TaskComment newStaffTaskComment(Tenant t, Task task) {
        return taskCommentRepository.saveAndFlush(TaskComment.builder().taskId(task.getId()).authorType("STAFF")
                .authorUserId(t.owner.getId()).body("c").createdAt(LocalDateTime.now()).build());
    }

    private WorkspaceInvitation newInvitation(Tenant t, User invitee) {
        return workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(t.ws()).invitedUserId(invitee.getId()).invitedById(t.owner.getId()).role(WorkspaceRole.MEMBER)
                .token(UUID.randomUUID().toString()).status(InvitationStatus.PENDING).expiresAt(LocalDateTime.now().plusDays(1)).build());
    }

    private static RecordPayrollPaymentRequest recordPayment(String userId) {
        return RecordPayrollPaymentRequest.builder().userId(userId).build();
    }

    private static CreatePayrollAdjustmentRequest adjustment(String userId) {
        return CreatePayrollAdjustmentRequest.builder().userId(userId).amountVnd(BigDecimal.ONE).reason("r").build();
    }

    private static UpdateBonusConfigRequest bonusConfig() {
        // Payroll period round A: bonus tiers replace the three fixed cells.
        return UpdateBonusConfigRequest.builder().tiers(java.util.List.of(UpdateBonusConfigRequest.Tier.builder()
                .rank(1).enabled(true).percent(BigDecimal.TEN).build())).build();
    }

    private static BillingProfileRequest billingProfile() {
        return BillingProfileRequest.builder().profileName("Studio").beneficiaryName("B").bankName("K").accountNumber("1").build();
    }

    private void trashProfile(String profileId) {
        Profile p = profileRepository.findById(profileId).orElseThrow();
        p.setStatus(ProfileStatus.SOFT_DELETED);
        p.setDeletedAt(LocalDateTime.now());
        p.setHardDeleteAfter(LocalDateTime.now().plusDays(30));
        profileRepository.save(p);
    }

    private Client newClient(Tenant t, String name) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID()).profileId(t.profile.getId()).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private void newShareLink(Tenant t, Client client, LocalDateTime revokedAt) {
        clientShareLinkRepository.save(ClientShareLink.builder().tokenHash(PortalTokenHasher.hash(UUID.randomUUID().toString()))
                .clientId(client.getId()).profileId(t.profile.getId()).createdAt(LocalDateTime.now()).revokedAt(revokedAt).build());
    }

    private void newInvoice(Tenant t, Client client, InvoiceStatus status, LocalDateTime issueDate) {
        Invoice saved = invoiceRepository.save(Invoice.builder().invoiceNumber("INV-" + UUID.randomUUID()).clientId(client.getId()).createdBy(t.owner.getId())
                .issueDate(issueDate).subtotalAmount(BigDecimal.TEN).depositDeducted(BigDecimal.ZERO).taxPercent(BigDecimal.ZERO)
                .taxAmount(BigDecimal.ZERO).totalDue(BigDecimal.TEN).billingSnapshot("{}").status(status)
                .workspaceId(t.ws()).profileId(t.profile.getId()).build());
        // Invoice editor (V99): the monthly cap also counts an invoice in the month it was CREATED (a back-dated invoice
        // must not escape it), so an invoice "of another month" is one created then, as every real one was.
        invoiceDatesJdbc.update("UPDATE \"Invoice\" SET \"createdAt\" = ? WHERE id = ?", issueDate, saved.getId());
    }

    private static CreateInvoiceRequest invoiceRequest(Integer clientId) {
        return CreateInvoiceRequest.builder().clientId(clientId).taskIds(List.of(UUID.randomUUID().toString()))
                .billingProfileId(UUID.randomUUID().toString()).requestedDepositDeduction(BigDecimal.ZERO).build();
    }
}
