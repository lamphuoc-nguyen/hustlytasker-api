package xyz.hustlytasker.finance.service.impl;

import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientBillingService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.response.InvoicePreviewResponse;
import xyz.hustlytasker.finance.dto.response.InvoiceResponse;
import xyz.hustlytasker.finance.dto.response.UnbilledTaskResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceItem;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.repository.InvoiceItemRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.finance.repository.PaymentRepository;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * F14 Giai đoạn C, chốt lại Giai đoạn E (2026-09-01) — xem javadoc {@link InvoiceService} và
 * {@code F14_FINANCE_INVOICE_CHECKLIST.md} §1 (D1-D8), §3 (cụm 1-2), §4 (state diagram).
 *
 * <p><b>D3 (Giai đoạn E):</b> {@code voidInvoice} BLOCKS một invoice đã {@code PAID} — quyết định sản phẩm,
 * lệch khỏi đọc mặc định của state diagram (xem {@link #rejectIfAlreadyPaid}). QA R1 review (2026-10-09): từ khi VQ-02 để
 * hoá đơn thu một phần ở SENT, D3 chặn cả hoá đơn CÓ khoản thu ({@link #rejectIfAnyPaymentRecorded}, cùng mã 1211) — void
 * không được bỏ lại khoản thu trên một hoá đơn VOID trong khi task trở về UNBILLED để lập hoá đơn lại đủ giá.
 *
 * <p><b>D8 rule×path finding #4 (Giai đoạn E):</b> {@code createInvoiceRecord} từ chối {@code taskIds} không
 * thuộc gia đình {@code clientId} của request (xem {@link #rejectIfAnyOutsideClientFamily}).
 *
 * <p><b>Số phải trả = subtotal − cọc THỰC trừ</b> (QA R1 VQ-01, 2026-10-09 — thay quy tắc cũ của Giai đoạn C
 * "{@code totalDue} = subtotal luôn", vốn trừ cọc của khách mà vẫn đòi đủ giá hoá đơn):
 * <ul>
 *   <li>{@code actualDeducted = max(0, min(requested, depositBalance, subtotal))} — yêu cầu bị chặn ở mức subtotal
 *       TRƯỚC khi clamp theo số dư, nên không bao giờ lấy cọc vượt quá giá trị hoá đơn;</li>
 *   <li>{@code totalDue = subtotal − actualDeducted} (không bao giờ âm), tính và lưu ngay trong transaction đã trừ cọc;</li>
 *   <li>{@code clientDepositDeducted = actualDeducted}, {@code depositDeducted} giữ nguyên số YÊU CẦU;</li>
 *   <li>{@code calculateInvoicePreview} dùng CÙNG công thức ({@link #expectedDepositDeduction}) với số dư hiện tại, nên
 *       form xem trước hiện đúng con số {@code createInvoiceRecord} sẽ lưu (trừ khi số dư đổi giữa hai lần gọi);</li>
 *   <li>{@code voidInvoice} hoàn đúng {@code clientDepositDeducted} (số thực trừ), không bao giờ hoàn số yêu cầu.</li>
 * </ul>
 * Hoá đơn tạo TRƯỚC bản vá này không được migrate (chờ chủ sản phẩm quyết): chúng vẫn mang {@code totalDue = subtotal}.
 * Trạng thái PAID của chúng được xét theo {@link #amountOwed} (số khách thật sự nợ), không theo {@code totalDue} đã lưu.
 *
 * <p><b>Payroll period, round B (KE-HOACH-KY-LUONG §2.5/§4.6, V85).</b> An invoice bills the tasks of ONE period when the
 * admin names one ({@code CreateInvoiceRequest.payrollPeriodId}):
 * <ul>
 *   <li>the period must belong to this workspace (any status): 1603 otherwise, before any task is read;</li>
 *   <li>every task must be in it: 1608 {@code FINANCE_TASK_PERIOD_MISMATCH} from the preview, from create's pre-check, and
 *       from the atomic claim itself ({@code TaskRepository.claimUnbilledTasksForInvoiceInPeriod} claims only tasks still in
 *       the period). So an id sent straight to create, or a task moved to another period between the check and the claim,
 *       is never billed under that period;</li>
 *   <li>without a named period, the invoice gets the one period ALL its tasks share (verified by the same period-bound
 *       claim: a task moved meanwhile makes create fail with 1205, nothing written); tasks in several periods, or any task
 *       without one ⇒ no period ({@code null});</li>
 *   <li>{@code Invoice.payrollPeriodId} is written once, on INSERT, and never changes. A task of the invoice moved to another
 *       period later (an admin move while both periods are OPEN, or Close moving unfinished work) does not move the
 *       invoice: the invoice keeps the period it was issued for.</li>
 * </ul>
 * The unbilled list and the invoice list take the same optional {@code periodId} filter (id / {@code none} / absent or
 * {@code all}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InvoiceServiceImpl implements InvoiceService {

    private static final String ADVISORY_LOCK_PREFIX = "finance:invoice:";

    private final WorkspaceAccessService workspaceAccessService;
    private final FinanceProfileResolver financeProfileResolver;
    private final ClientRepository clientRepository;
    private final ClientBillingService clientBillingService;
    private final TaskRepository taskRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceItemRepository invoiceItemRepository;
    private final BillingProfileRepository billingProfileRepository;
    private final EmailService emailService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final EntityManager entityManager;
    private final EntitlementsService entitlementsService;
    private final QuotaService quotaService;
    private final AgencyBrandService agencyBrandService;
    // QA R1 review: voidInvoice đọc tổng khoản thu dưới khoá hoá đơn (cùng module finance, không cần mở Modulith).
    private final PaymentRepository paymentRepository;
    // Payroll period round B: periods of the workspace (owned by payroll) through task's port — finance -> task::rank.
    private final PayrollPeriodQuery payrollPeriodQuery;
    // Video review R2 (SPEC.md §2.1.5 / §3.2): every finance read and write needs VIEW_MONEY over the workspace (1615).
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;

    @Override
    public List<UnbilledTaskResponse> getUnbilledTasks(String callerUserId, String workspaceId, Integer clientId,
                                                       String periodId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        // Round B: an id that is not a period of this workspace is 1603 (after the access check, so strangers learn nothing).
        PeriodFilter filter = periodFilter(periodId, workspaceId);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);

        // msg#7 — gia đình client (root + sub-client), đúng phạm vi ClientRepository.findPortalScope (F09 B5).
        List<Integer> clientIds = clientRepository.findPortalScope(clientId, profileId).stream()
                .map(Client::getId)
                .toList();
        if (clientIds.isEmpty()) {
            // IN () không hợp lệ ở một số provider — cùng phòng vệ PortalSnapshotServiceImpl.build.
            return List.of();
        }

        List<Task> tasks = filter.any()
                ? taskRepository.findUnbilledTasksByWorkspaceIdAndClientIdIn(workspaceId, clientIds)
                : taskRepository.findUnbilledTasksInPeriodByWorkspaceIdAndClientIdIn(workspaceId, clientIds,
                        filter.withoutPeriod(), filter.withoutPeriod() ? "" : filter.periodId());
        Map<String, String> names = periodNames(workspaceId, tasks.stream().map(Task::getPayrollPeriodId).toList());
        return tasks.stream()
                .map(t -> toUnbilledTaskResponse(t, names.get(t.getPayrollPeriodId())))
                .toList();
    }

    @Override
    public InvoicePreviewResponse calculateInvoicePreview(String callerUserId, String workspaceId,
                                                            CreateInvoiceRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        // Round B: the period asked must be one of this workspace's (1603) — checked before any task is read.
        PayrollPeriodQuery.PeriodState askedPeriod = askedPeriod(request.getPayrollPeriodId(), workspaceId);
        // Audit 2026-09-12: load task CHỈ trong workspace của đường dẫn — bản cũ findAllById trần trả tiêu đề + giá task
        // của tenant khác cho admin của bất kỳ workspace nào. Id ngoài workspace = "không tìm thấy", như id không tồn tại.
        // Đứng TRƯỚC rejectIfAnyAlreadyInvoiced: câu đếm đó không lọc workspace, để trước là oracle "task lạ đã lập
        // hoá đơn chưa".
        List<Task> tasks = taskRepository.findAllByIdInAndWorkspaceId(request.getTaskIds(), workspaceId);
        if (tasks.size() != request.getTaskIds().stream().distinct().count()) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        rejectIfAnyAlreadyInvoiced(request.getTaskIds());
        // QA R3 VQ-06: an id of a cancelled/archived task sent straight here (the list never offers it) is refused.
        rejectIfAnyNotBillable(request.getTaskIds(), workspaceId);
        // Round B (1608): with a period asked, every task must be in it — the same rule create and its claim apply.
        rejectIfAnyOutsidePeriod(request.getTaskIds(), workspaceId, askedPeriod);
        PayrollPeriodQuery.PeriodState invoicePeriod = askedPeriod != null ? askedPeriod : sharedPeriod(tasks, workspaceId);

        BigDecimal subtotal = subtotalOf(tasks);
        // Giai đoạn D — scope theo profileId, KHÔNG clientRepository.findById(id) trần: bản gốc rò rỉ
        // depositBalance của một client thuộc profile/workspace KHÁC cho bất kỳ admin nào đoán đúng một
        // clientId nguyên nhỏ (Client.id là serial int, dễ enum) — một IDOR cross-tenant thật, bắt được
        // lúc dựng bảng rule × path (Giai đoạn D) chứ không phải từ diagram. Cùng nguyên tắc "not found"
        // hiện có: client không thuộc profile này thì coi như không tìm thấy, trả về ZERO, không ném lỗi
        // (trường này chỉ là số ước lượng cho admin xem trước, không phải cổng chặn).
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        BigDecimal currentBalance = clientRepository.findByIdAndProfileId(request.getClientId(), profileId)
                .map(Client::getDepositBalance)
                .orElse(BigDecimal.ZERO);
        // QA R1 VQ-01: cùng công thức createInvoiceRecord sẽ lưu, với số dư HIỆN TẠI (create clamp lại dưới khoá hàng).
        BigDecimal expectedDeduction = expectedDepositDeduction(
                request.getRequestedDepositDeduction(), currentBalance, subtotal);

        return InvoicePreviewResponse.builder()
                .items(tasks.stream().map(InvoiceServiceImpl::toPreviewItem).toList())
                .subtotalAmount(subtotal)
                .requestedDepositDeduction(request.getRequestedDepositDeduction())
                .currentDepositBalance(currentBalance)
                .expectedDepositDeduction(expectedDeduction)
                .totalDue(totalDueAfterDeposit(subtotal, expectedDeduction))
                .payrollPeriodId(invoicePeriod == null ? null : invoicePeriod.id())
                .payrollPeriodName(invoicePeriod == null ? null : invoicePeriod.name())
                .build();
    }

    @Override
    @Transactional
    public InvoiceResponse createInvoiceRecord(String callerUserId, String workspaceId,
                                                CreateInvoiceRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        // Round B: an unknown period or another workspace's is 1603, before anything is read or written.
        PayrollPeriodQuery.PeriodState askedPeriod = askedPeriod(request.getPayrollPeriodId(), workspaceId);
        // msg#19-20 — pre-check NGOÀI phần claim, fail nhanh trước khi build bất kỳ thứ gì.
        rejectIfAnyAlreadyInvoiced(request.getTaskIds());
        // QA R3 VQ-06: same billable rule as the list and the claim — refused before any row or deposit is touched.
        rejectIfAnyNotBillable(request.getTaskIds(), workspaceId);
        // Round B (1608): with a period asked, every task must be in it — refused before any row or deposit is touched; the
        // claim below applies the same rule again (an id sent straight here, or a task moved meanwhile, is never claimed).
        rejectIfAnyOutsidePeriod(request.getTaskIds(), workspaceId, askedPeriod);

        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        // F17 E: khoá ghi theo gói, tính năng INVOICING, trần hoá đơn/tháng (Studio 5 — hàng tiêu thụ duy nhất, D4a).
        entitlementsService.assertWriteAllowed(profileId);
        entitlementsService.requireFeature(profileId, "INVOICING");
        quotaService.assertCanIssueInvoice(profileId);
        BillingProfile billingProfile = billingProfileRepository
                .findByIdAndProfileId(request.getBillingProfileId(), profileId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_BILLING_PROFILE_NOT_FOUND));

        List<Task> tasks = taskRepository.findAllById(request.getTaskIds());
        // Giai đoạn D rule×path finding #4, chốt lại Giai đoạn E: taskIds phải thuộc gia đình clientId
        // của request (root + sub-client) — cùng phạm vi getUnbilledTasks/msg#7 (ClientRepository
        // .findPortalScope). Trước bản vá này, một admin (hoặc UI lỗi) có thể gán task của Client X vào
        // hoá đơn của Client Y miễn cả hai cùng workspace và task đang UNBILLED.
        rejectIfAnyOutsideClientFamily(tasks, request.getClientId(), profileId);
        // Round B: the period stamped on the invoice — the one asked, else the one period all its tasks share (else none).
        // When there is one, the claim is bound to it, so the stamp always matches the tasks actually claimed.
        PayrollPeriodQuery.PeriodState invoicePeriod = askedPeriod != null ? askedPeriod : sharedPeriod(tasks, workspaceId);
        BigDecimal subtotal = subtotalOf(tasks);
        LocalDateTime now = LocalDateTime.now(clock);

        // msg#22 — status LUÔN SENT (D4), không bao giờ để DEFAULT 'DRAFT' của cột tự chạy. totalDue = subtotal chỉ là
        // giá trị tạm để có id cho bước claim; được ghi lại thành subtotal − cọc thực trừ ngay bên dưới (QA R1 VQ-01).
        Invoice invoice = Invoice.builder()
                .invoiceNumber(generateInvoiceNumber(now))
                .clientId(request.getClientId())
                .workspaceId(workspaceId)
                .profileId(profileId)
                .createdBy(callerUserId)
                .issueDate(now)
                .dueDate(request.getDueDate())
                .subtotalAmount(subtotal)
                .depositDeducted(request.getRequestedDepositDeduction())
                .taxPercent(BigDecimal.ZERO)
                .taxAmount(BigDecimal.ZERO)
                .totalDue(subtotal)
                .status(InvoiceStatus.SENT)
                // QA R3 VQ-07: the issuer is frozen with the bank fields — both PDF routes print it from here.
                .billingSnapshot(writeBillingSnapshot(billingProfile, issuerNameOf(profileId)))
                .payrollPeriodId(invoicePeriod == null ? null : invoicePeriod.id())
                .build();
        invoice = invoiceRepository.save(invoice);

        // msg#23-27 — claim task nguyên tử + trừ cọc CLAMP đều chạm hàng đang bị tranh chấp bởi các
        // request createInvoiceRecord khác chạy song song (Task theo taskIds, Client theo clientId).
        // Bọc chung MỘT try/catch: dưới tải đồng thời cao, Postgres có thể tự phát hiện deadlock
        // (CannotAcquireLockException, một ConcurrencyFailureException) ở CẢ hai điểm — claim UPDATE
        // nhiều dòng chồng lấn, lẫn SELECT ... FOR UPDATE của deductForInvoice khoá cùng một hàng Client —
        // thay vì chỉ đơn thuần chờ khoá rồi thấy claimed=0. Về MẶT Ý NGHĨA cả hai đều là "một request
        // khác đang tranh chấp đúng tài nguyên này", cùng kết luận với claimed != size(), nên trả cùng lỗi
        // thay vì để lộ ra một 500 (bug thật, bắt bởi FinanceInvoiceCreateRaceIntegrationTest/
        // FinanceDepositClampRaceIntegrationTest Giai đoạn D — Giai đoạn C không chạy được test
        // Testcontainers vì Docker không sẵn sàng lúc đó nên hai deadlock này lọt qua).
        BigDecimal actualDeducted;
        try {
            int claimed = invoicePeriod == null
                    ? taskRepository.claimUnbilledTasksForInvoice(request.getTaskIds(), workspaceId, invoice.getId())
                    : taskRepository.claimUnbilledTasksForInvoiceInPeriod(
                            request.getTaskIds(), workspaceId, invoice.getId(), invoicePeriod.id());
            if (claimed != request.getTaskIds().size()) {
                // QA R3 VQ-06: the claim applies the billable rule too — a task cancelled/archived since the pre-check is
                // named as such, anything else is the concurrent-invoice race it always was. The transaction rolls back.
                rejectIfAnyNotBillable(request.getTaskIds(), workspaceId);
                // Round B: a task outside the period the admin asked for is named as such (1608). A task that left the
                // period its siblings shared (no period asked) is a concurrent change: 1205, reload and pick again.
                rejectIfAnyOutsidePeriod(request.getTaskIds(), workspaceId, askedPeriod);
                throw new AppException(ErrorCode.FINANCE_CONCURRENT_INVOICE);
            }

            String invoiceId = invoice.getId();
            List<InvoiceItem> items = tasks.stream()
                    .map(t -> InvoiceItem.builder()
                            .invoiceId(invoiceId)
                            .taskId(t.getId())
                            .description(t.getTitle())
                            .quantity(1)
                            .unitPrice(t.getJobPriceUSD())
                            .amount(t.getJobPriceUSD())
                            .build())
                    .toList();
            invoiceItemRepository.saveAll(items);

            // msg#26-27 — trừ cọc CLAMP (D5), ghi lại số THỰC trừ (khác depositDeducted = số YÊU CẦU). QA R1 VQ-01: yêu
            // cầu được chặn ở mức subtotal TRƯỚC khi deductForInvoice clamp theo số dư đã khoá — kết quả đúng bằng
            // expectedDepositDeduction(requested, số dư lúc khoá, subtotal), cùng công thức preview dùng.
            actualDeducted = clientBillingService.deductForInvoice(
                    request.getClientId(), capRequestAtSubtotal(request.getRequestedDepositDeduction(), subtotal));
        } catch (org.springframework.dao.ConcurrencyFailureException e) {
            log.warn("finance.invoice.claim_lost_to_deadlock invoiceId={} taskIds={} clientId={}",
                    invoice.getId(), request.getTaskIds(), request.getClientId(), e);
            throw new AppException(ErrorCode.FINANCE_CONCURRENT_INVOICE);
        }
        if (actualDeducted == null) {
            actualDeducted = BigDecimal.ZERO;
        }
        invoice.setClientDepositDeducted(actualDeducted);
        // QA R1 VQ-01: số phải trả là phần còn lại sau cọc thực trừ, lưu cùng transaction với lượt trừ cọc.
        invoice.setTotalDue(totalDueAfterDeposit(subtotal, actualDeducted));
        invoice = invoiceRepository.save(invoice);

        // msg#29 — fire-and-forget, best-effort ở cuối transaction (cùng vị trí AuditLogService.record
        // của PayrollPaymentServiceImpl.confirm). Không có địa chỉ ⇒ không gửi, không phải lỗi.
        if (request.getClientEmail() != null && !request.getClientEmail().isBlank()) {
            emailService.sendInvoiceCreatedEmail(request.getClientEmail(), invoice.getInvoiceNumber(),
                    invoice.getTotalDue(), billingProfile.getCurrency(),
                    agencyBrandService.forProfile(profileId).toMailBrand());
        }

        return toResponse(invoice, invoicePeriod == null ? null : invoicePeriod.name());
    }

    @Override
    /** AF A3 allowlist (Q-AF-7 = (b)): danh sách hoá đơn là dữ liệu người dùng cần lấy về khi gói LOCKED — IgnoringLock. */
    public List<InvoiceResponse> getClientInvoices(String callerUserId, String workspaceId, Integer clientId,
                                                   String periodId) {
        workspaceAccessService.verifyAccessIgnoringLock(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        // Round B: same period filter as the unbilled list (absent = every period, "none", or one period of this workspace).
        PeriodFilter filter = periodFilter(periodId, workspaceId);
        List<Invoice> invoices;
        if (filter.any()) {
            invoices = invoiceRepository.findByWorkspaceIdAndClientIdOrderByIssueDateDesc(workspaceId, clientId);
        } else if (filter.withoutPeriod()) {
            invoices = invoiceRepository.findByWorkspaceIdAndClientIdAndPayrollPeriodIdIsNullOrderByIssueDateDesc(
                    workspaceId, clientId);
        } else {
            invoices = invoiceRepository.findByWorkspaceIdAndClientIdAndPayrollPeriodIdOrderByIssueDateDesc(
                    workspaceId, clientId, filter.periodId());
        }
        Map<String, String> names = periodNames(workspaceId, invoices.stream().map(Invoice::getPayrollPeriodId).toList());
        return invoices.stream()
                .map(i -> toResponse(i, names.get(i.getPayrollPeriodId())))
                .toList();
    }

    @Override
    @Transactional
    public InvoiceResponse voidInvoice(String callerUserId, String workspaceId, String invoiceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        // F17 F: void là đường GHI lên sổ tiền — khoá theo gói (ô "voidInvoice" của bảng rule × path). Đặt TRƯỚC
        // advisory lock và entityManager.clear() để không chen vào điệu re-read có chủ ý bên dưới.
        entitlementsService.assertWriteAllowed(financeProfileResolver.resolveProfileId(workspaceId));

        // Fast pre-check TRƯỚC khi khoá — cùng khuôn PayrollBonusServiceImpl.calculate's msg#14-15.
        Invoice fastCheckInvoice = loadInvoiceOrThrow(invoiceId, workspaceId);
        rejectIfAlreadyVoid(fastCheckInvoice);
        rejectIfAlreadyPaid(fastCheckInvoice);

        // §4 — pg_advisory_xact_lock TRƯỚC khi re-read, đảm bảo hoàn cọc tối đa MỘT lần dưới race.
        invoiceRepository.acquireAdvisoryLock(ADVISORY_LOCK_PREFIX + invoiceId);

        // entityManager.clear() TRƯỚC re-read — bắt buộc, không phải phòng thủ thừa. Fast pre-check phía
        // trên đã load CÙNG Invoice này vào persistence context của CHÍNH transaction này; nếu không dọn,
        // findByIdAndWorkspaceId dưới đây vẫn CHẠY một SELECT thật, nhưng Hibernate vứt kết quả cột mới và
        // trả lại nguyên con object đã cache theo id (identity map) — nghĩa là "re-read dưới khoá" chỉ là
        // vỏ, không bao giờ thấy VOID mà một transaction khác vừa commit trong lúc request này chờ khoá.
        // Bug này có thật, không phải lý thuyết: FinanceVoidInvoiceRaceIntegrationTest (Giai đoạn D, Docker
        // thật) bắt được cả 5 request void đồng thời cùng trả 200 trước khi có dòng clear() này.
        entityManager.clear();
        Invoice invoice = loadInvoiceOrThrow(invoiceId, workspaceId);
        rejectIfAlreadyVoid(invoice);
        // D3 (chốt lại Giai đoạn E, 2026-09-01): sản phẩm chọn CHẶN void một invoice đã PAID — lệch khỏi
        // đọc mặc định "faithful to diagram" của Giai đoạn C (state diagram tự nó không chặn PAID, nhưng
        // đây là quyết định sản phẩm được hỏi rõ, không phải suy đoán). Re-check dưới khoá vì PAID có thể
        // được ghi SAU fast pre-check nhưng TRƯỚC khi request này giành được lock (recordPayment giữ CÙNG khoá này
        // khi tính lại trạng thái — QA R1 VQ-02).
        rejectIfAlreadyPaid(invoice);
        // QA R1 review: hoá đơn thu MỘT PHẦN nay ở SENT (VQ-02) — vẫn phải chặn, dưới cùng khoá mà recordPayment giữ khi lưu
        // khoản thu, nên tổng đọc ở đây là mới nhất.
        rejectIfAnyPaymentRecorded(invoice, workspaceId);

        // QA R1 review: task đã bị một lượt void TRƯỚC nhả ra (hàng cũ mà lỗi VQ-02 lật VOID → PAID, rồi xoá thu đưa về SENT)
        // ⇒ cọc đã hoàn lần đó; void lần này chỉ trả hoá đơn về VOID, KHÔNG hoàn cọc lần hai. Đọc TRƯỚC khi reverse.
        boolean releasedByEarlierVoid = invoiceRepository.tasksReleasedByEarlierVoid(invoiceId);
        taskRepository.reverseInvoicedTasksForInvoice(invoiceId, workspaceId);
        if (releasedByEarlierVoid) {
            log.warn("finance.invoice.void_without_refund invoiceId={} reason=tasks_released_by_earlier_void "
                    + "clientDepositDeducted={}", invoiceId, invoice.getClientDepositDeducted());
        } else {
            // Hoàn đúng số THỰC đã trừ (clientDepositDeducted), không bao giờ số yêu cầu depositDeducted — QA R1 VQ-01.
            clientBillingService.refund(invoice.getClientId(), invoice.getClientDepositDeducted());
        }
        invoice.setStatus(InvoiceStatus.VOID);
        invoice = invoiceRepository.save(invoice);

        String periodName = invoice.getPayrollPeriodId() == null ? null : payrollPeriodQuery
                .stateOf(invoice.getPayrollPeriodId(), workspaceId).map(PayrollPeriodQuery.PeriodState::name).orElse(null);
        return toResponse(invoice, periodName);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /**
     * Round B — a {@code periodId} query filter: {@code any} (absent/blank or {@code all}), {@code withoutPeriod}
     * ({@value InvoiceService#WITHOUT_PERIOD}, any case) or ONE period of the workspace ({@code periodId}).
     */
    private record PeriodFilter(boolean any, boolean withoutPeriod, String periodId) {
    }

    /** Parses a {@code periodId} filter; an id that is not a period of {@code workspaceId} is 1603 (unknown and foreign alike). */
    private PeriodFilter periodFilter(String raw, String workspaceId) {
        if (raw == null || raw.isBlank()) {
            return new PeriodFilter(true, false, null);
        }
        String value = raw.trim();
        // Round B review: "all" (any case) = every period, the same word the reports take (PayrollPeriodQuery.ALL_PERIODS),
        // so one shared period picker works on every screen. Period ids are UUIDs: "all" and "none" never name a period.
        if (PayrollPeriodQuery.ALL_PERIODS.equalsIgnoreCase(value)) {
            return new PeriodFilter(true, false, null);
        }
        if (WITHOUT_PERIOD.equalsIgnoreCase(value)) {
            return new PeriodFilter(false, true, null);
        }
        return new PeriodFilter(false, false, requirePeriod(value, workspaceId).id());
    }

    /** {@code CreateInvoiceRequest.payrollPeriodId}: null when not asked (absent/blank), else a period of this workspace (1603). */
    private PayrollPeriodQuery.PeriodState askedPeriod(String raw, String workspaceId) {
        return raw == null || raw.isBlank() ? null : requirePeriod(raw.trim(), workspaceId);
    }

    private PayrollPeriodQuery.PeriodState requirePeriod(String periodId, String workspaceId) {
        return payrollPeriodQuery.stateOf(periodId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));
    }

    /**
     * Round B — the period an invoice of {@code tasks} gets when none is asked: the ONE period every task carries (none
     * without a period, all the same id), provided it is a period of this workspace; else {@code null}.
     */
    private PayrollPeriodQuery.PeriodState sharedPeriod(List<Task> tasks, String workspaceId) {
        Set<String> periodIds = new HashSet<>();
        for (Task t : tasks) {
            if (t.getPayrollPeriodId() == null) {
                return null;
            }
            periodIds.add(t.getPayrollPeriodId());
        }
        if (periodIds.size() != 1) {
            return null;
        }
        return payrollPeriodQuery.stateOf(periodIds.iterator().next(), workspaceId).orElse(null);
    }

    /**
     * Round B (1608 {@code FINANCE_TASK_PERIOD_MISMATCH}) — with a period asked, refuses the whole selection when any task
     * of it (in this workspace) is in another period or in none. The rule's last word is the claim
     * ({@code TaskRepository.claimUnbilledTasksForInvoiceInPeriod}); this names the cause. No period asked: nothing to check.
     */
    private void rejectIfAnyOutsidePeriod(List<String> taskIds, String workspaceId, PayrollPeriodQuery.PeriodState asked) {
        if (asked != null && taskRepository.countOutsidePayrollPeriodByIdInAndWorkspaceId(taskIds, workspaceId, asked.id()) > 0) {
            throw new AppException(ErrorCode.FINANCE_TASK_PERIOD_MISMATCH);
        }
    }

    /**
     * Round B — id → current name of the workspace's periods, read once per call and only when some row has a period. A null
     * key maps to nothing. Periods of other workspaces never resolve (the port lists this workspace's only).
     */
    private Map<String, String> periodNames(String workspaceId, List<String> periodIds) {
        Map<String, String> names = new HashMap<>();
        if (periodIds.stream().anyMatch(Objects::nonNull)) {
            payrollPeriodQuery.listPeriods(workspaceId).forEach(p -> names.put(p.id(), p.name()));
        }
        return names;
    }

    private void rejectIfAnyOutsideClientFamily(List<Task> tasks, Integer clientId, String profileId) {
        Set<Integer> family = clientRepository.findPortalScope(clientId, profileId).stream()
                .map(Client::getId)
                .collect(Collectors.toSet());
        boolean anyOutside = tasks.stream()
                .map(Task::getClientId)
                .anyMatch(id -> !family.contains(id));
        if (anyOutside) {
            throw new AppException(ErrorCode.FINANCE_TASK_CLIENT_MISMATCH);
        }
    }

    /**
     * QA R3 VQ-06 — refuses the whole selection when any task in it (in this workspace) is cancelled or archived. The rule
     * itself lives in ONE place, {@code TaskRepository.BILLABLE_TASK}, shared with the unbilled list and the claim.
     */
    private void rejectIfAnyNotBillable(List<String> taskIds, String workspaceId) {
        if (taskRepository.countNotBillableByIdInAndWorkspaceId(taskIds, workspaceId) > 0) {
            throw new AppException(ErrorCode.FINANCE_TASK_NOT_BILLABLE);
        }
    }

    private void rejectIfAnyAlreadyInvoiced(List<String> taskIds) {
        long billedCount = taskRepository.countByIdInAndInvoiceStatus(taskIds, InvoiceTaskStatus.INVOICED);
        if (billedCount > 0) {
            throw new AppException(ErrorCode.FINANCE_TASK_ALREADY_INVOICED);
        }
    }

    private Invoice loadInvoiceOrThrow(String invoiceId, String workspaceId) {
        return invoiceRepository.findByIdAndWorkspaceId(invoiceId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND));
    }

    private void rejectIfAlreadyVoid(Invoice invoice) {
        if (invoice.getStatus() == InvoiceStatus.VOID) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_ALREADY_VOID);
        }
    }

    private void rejectIfAlreadyPaid(Invoice invoice) {
        if (invoice.getStatus() == InvoiceStatus.PAID) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_ALREADY_PAID);
        }
    }

    /**
     * QA R1 review (2026-10-09) — D3 mở rộng: hoá đơn còn BẤT KỲ khoản thu nào gắn với nó thì không void được (cùng mã
     * {@code FINANCE_INVOICE_ALREADY_PAID}); admin xoá các khoản thu trước. Không thì void hoàn cọc, trả task về UNBILLED
     * (lập hoá đơn lại đủ giá) mà khoản thu vẫn trỏ vào hoá đơn VOID — tiền khách đã trả không được ghi có ở đâu cả.
     * Caller PHẢI đang giữ advisory lock của hoá đơn.
     */
    private void rejectIfAnyPaymentRecorded(Invoice invoice, String workspaceId) {
        BigDecimal paid = paymentRepository.sumAmountByWorkspaceIdAndInvoiceId(workspaceId, invoice.getId());
        if (paid != null && paid.signum() > 0) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_ALREADY_PAID);
        }
    }

    private static BigDecimal subtotalOf(List<Task> tasks) {
        return tasks.stream()
                .map(Task::getJobPriceUSD)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * QA R1 VQ-01 — phần cọc YÊU CẦU được phép áp vào hoá đơn này, trước khi xét số dư:
     * {@code max(0, min(requested, subtotal))}. {@code null} coi như 0.
     */
    static BigDecimal capRequestAtSubtotal(BigDecimal requested, BigDecimal subtotal) {
        return zeroIfNull(requested).min(zeroIfNull(subtotal)).max(BigDecimal.ZERO);
    }

    /**
     * QA R1 VQ-01 — công thức DUY NHẤT cho số cọc trừ vào một hoá đơn:
     * {@code max(0, min(requested, depositBalance, subtotal))}. Preview gọi thẳng với số dư hiện tại;
     * {@code createInvoiceRecord} truyền {@link #capRequestAtSubtotal} cho {@code ClientBillingService.deductForInvoice},
     * nơi phần {@code min(…, depositBalance)} chạy dưới khoá hàng — cùng kết quả.
     */
    static BigDecimal expectedDepositDeduction(BigDecimal requested, BigDecimal depositBalance, BigDecimal subtotal) {
        return capRequestAtSubtotal(requested, subtotal).min(zeroIfNull(depositBalance)).max(BigDecimal.ZERO);
    }

    /** QA R1 VQ-01 — {@code totalDue = subtotal − cọc thực trừ}, không bao giờ âm. */
    static BigDecimal totalDueAfterDeposit(BigDecimal subtotal, BigDecimal depositDeducted) {
        return zeroIfNull(subtotal).subtract(zeroIfNull(depositDeducted)).max(BigDecimal.ZERO);
    }

    /**
     * QA R1 review (2026-10-09) — số tiền khách THỰC nợ trên một hoá đơn, thứ {@code PaymentServiceImpl} so với tổng khoản
     * thu để quyết định PAID: {@code min(totalDue, subtotal + tax − clientDepositDeducted)}, làm tròn tới cent (HALF_UP).
     * <ul>
     *   <li>hoá đơn tạo sau VQ-01: hai vế bằng nhau, kết quả đúng {@code totalDue};</li>
     *   <li>hoá đơn tạo TRƯỚC VQ-01 (lưu {@code totalDue = subtotal} dù đã trừ cọc): vế phải là số khách thật sự nợ, nên
     *       khách trả đủ phần còn lại là PAID mà không cần sửa dữ liệu hay ghi một khoản thu giả;</li>
     *   <li>hoá đơn của app cũ ({@code totalDue = subtotal + tax − cọc yêu cầu}, gồm cả trả trước tự do): {@code totalDue}
     *       không lớn hơn vế phải, nên giữ nguyên;</li>
     *   <li>làm tròn cent: giá task không giới hạn số lẻ, còn UI ghi thu và hiển thị theo cent — không làm tròn thì một
     *       tổng 33.334 không bao giờ PAID từ khoản thu $33.33 mà UI cho nhập.</li>
     * </ul>
     * Thiếu {@code subtotalAmount} (cột NOT NULL, chỉ gặp ở object dựng tay) ⇒ chỉ dùng {@code totalDue}, không bao giờ coi
     * là nợ 0.
     */
    static BigDecimal amountOwed(Invoice invoice) {
        BigDecimal owed = zeroIfNull(invoice.getTotalDue());
        if (invoice.getSubtotalAmount() != null) {
            owed = owed.min(totalDueAfterDeposit(
                    invoice.getSubtotalAmount().add(zeroIfNull(invoice.getTaxAmount())),
                    invoice.getClientDepositDeducted()));
        }
        return owed.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal zeroIfNull(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /**
     * Không message nào tả thuật toán sinh số hoá đơn — {@code "INV-" + năm + "-" + 8 ký tự đầu của một
     * UUID mới, viết hoa}: luôn duy nhất (không phải bộ đếm cần khoá/đếm lại), không bịa quy tắc tuần tự
     * nào chưa được xác nhận. Mở cho refine sau nếu sản phẩm cần định dạng khác.
     */
    private static String generateInvoiceNumber(LocalDateTime now) {
        return "INV-" + now.getYear() + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    /**
     * Ảnh chụp {@code BillingProfile} lúc phát hành (A6) — đúng 6 trường {@code PortalBillingInfo}/
     * {@code whitelistBilling} (F09) đọc lại sau này, để một hoá đơn cũ vẫn hiện đúng số tài khoản của
     * thời điểm đó dù {@code BillingProfile} gốc bị sửa/xoá sau này.
     */
    private String writeBillingSnapshot(BillingProfile p, String issuerName) {
        Map<String, String> snapshot = Map.of(
                // QA R3 VQ-07: the agency issuing the invoice, as named at issue — printed at the top of its PDF on both
                // routes (portal.pdf.IssuedInvoiceSnapshot.ISSUER_NAME), never the live agency profile. Not part of the
                // client's bank whitelist (PortalBillingInfo).
                xyz.hustlytasker.portal.pdf.IssuedInvoiceSnapshot.ISSUER_NAME, nz(issuerName),
                "beneficiaryName", nz(p.getBeneficiaryName()),
                "bankName", nz(p.getBankName()),
                "accountNumber", nz(p.getAccountNumber()),
                "swiftCode", nz(p.getSwiftCode()),
                "address", nz(p.getAddress()),
                "currency", nz(p.getCurrency())
        );
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (RuntimeException e) {
            log.error("finance.invoice.billing_snapshot_write_failed billingProfileId={}", p.getId(), e);
            throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR);
        }
    }

    /** QA R3 VQ-07 — the issuing agency's name right now ({@code Profile.name}, the name its PDFs printed so far). */
    private String issuerNameOf(String profileId) {
        xyz.hustlytasker.billing.service.AgencyBrand brand = agencyBrandService.forProfile(profileId);
        return brand == null ? null : brand.agencyName();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static UnbilledTaskResponse toUnbilledTaskResponse(Task t, String periodName) {
        return UnbilledTaskResponse.builder()
                .id(t.getId())
                .title(t.getTitle())
                .clientId(t.getClientId())
                .jobPriceUSD(t.getJobPriceUSD())
                .payrollPeriodId(t.getPayrollPeriodId())
                .payrollPeriodName(periodName)
                .build();
    }

    private static InvoicePreviewResponse.PreviewItem toPreviewItem(Task t) {
        return InvoicePreviewResponse.PreviewItem.builder()
                .taskId(t.getId())
                .description(t.getTitle())
                .quantity(1)
                .unitPrice(t.getJobPriceUSD())
                .amount(t.getJobPriceUSD())
                .build();
    }

    private static InvoiceResponse toResponse(Invoice i, String periodName) {
        return InvoiceResponse.builder()
                .id(i.getId())
                .invoiceNumber(i.getInvoiceNumber())
                .clientId(i.getClientId())
                .workspaceId(i.getWorkspaceId())
                .createdBy(i.getCreatedBy())
                .issueDate(i.getIssueDate())
                .dueDate(i.getDueDate())
                .subtotalAmount(i.getSubtotalAmount())
                .depositDeducted(i.getDepositDeducted())
                .clientDepositDeducted(i.getClientDepositDeducted())
                .totalDue(i.getTotalDue())
                .status(i.getStatus() == null ? null : i.getStatus().name())
                .payrollPeriodId(i.getPayrollPeriodId())
                .payrollPeriodName(i.getPayrollPeriodId() == null ? null : periodName)
                .build();
    }
}
