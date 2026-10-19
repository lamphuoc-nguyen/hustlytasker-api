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
        Draft d = draft(callerUserId, workspaceId, request);
        InvoiceSheet.Sheet sheet = d.sheet();
        InvoiceSheet.Totals totals = sheet.totals();
        return InvoicePreviewResponse.builder()
                .items(sheet.lines().stream().map(InvoiceServiceImpl::toPreviewItem).toList())
                .subtotalAmount(totals.subtotal())
                .discountPercent(totals.discountPercent())
                .discountAmount(totals.discountAmount())
                .taxPercent(totals.taxPercent())
                .taxAmount(totals.taxAmount())
                .amountBeforeDeposit(totals.amountBeforeDeposit())
                .requestedDepositDeduction(request.getRequestedDepositDeduction())
                .currentDepositBalance(d.currentBalance())
                .expectedDepositDeduction(d.expectedDeduction())
                .totalDue(d.totalDue())
                .payrollPeriodId(d.period() == null ? null : d.period().id())
                .payrollPeriodName(d.period() == null ? null : d.period().name())
                .currency(sheet.currency())
                .currencyScale(sheet.scale())
                .invoiceNumber(sheet.texts().invoiceNumber())
                .issueDate(sheet.issueDate())
                .defaultIssuerName(d.issuerName())
                .defaultBillToName(d.client() == null ? null : d.client().getName())
                .unlinedTaskIds(request.getItems() == null ? List.of() : sheet.unlinedTaskIds(d.selectedIds()))
                .issues(d.issues().stream().map(i -> InvoicePreviewResponse.Issue.builder()
                        .field(i.field()).code(i.code().getCode()).message(i.code().getMessage()).build()).toList())
                .build();
    }

    /**
     * Invoice editor (V99) — the preview as the PDF the client would receive: the same draft as
     * {@link #calculateInvoicePreview}, mapped the way an issued invoice is printed (issuer and BILL TO blocks with their
     * defaults, the billing profile's bank fields, the expected deposit), stamped PREVIEW. The number is the custom one, else
     * {@code "DRAFT"} (the real one is assigned at create). Read-only, like the preview.
     */
    @Override
    public xyz.hustlytasker.portal.pdf.InvoicePdfData previewPdfData(String callerUserId, String workspaceId,
                                                                       CreateInvoiceRequest request) {
        Draft d = draft(callerUserId, workspaceId, request);
        InvoiceSheet.Sheet sheet = d.sheet();
        InvoiceSheet.Totals totals = sheet.totals();
        InvoiceSheet.Texts texts = sheet.texts();
        BillingProfile bp = d.billingProfile();
        InvoiceSheet.Party billTo = texts.billTo();
        String billToName = billTo.name() != null ? billTo.name() : d.client() == null ? null : d.client().getName();
        return xyz.hustlytasker.portal.pdf.InvoicePdfData.builder()
                .preview(true)
                .issuerName(texts.issuer().name() != null ? texts.issuer().name() : d.issuerName())
                .issuerAddress(texts.issuer().address())
                .issuerEmail(texts.issuer().email())
                .invoiceNumber(texts.invoiceNumber() != null ? texts.invoiceNumber() : "DRAFT")
                .issueDate(sheet.issueDate())
                .dueDate(request.getDueDate())
                .subtotal(totals.subtotal())
                .totalDue(d.totalDue())
                .currency(sheet.currency())
                .billing(bp == null ? null : xyz.hustlytasker.portal.pdf.PortalBillingInfo.builder()
                        .beneficiaryName(bp.getBeneficiaryName()).bankName(bp.getBankName())
                        .accountNumber(bp.getAccountNumber()).swiftCode(bp.getSwiftCode()).address(bp.getAddress())
                        .currency(sheet.currency()).build())
                .items(sheet.lines().stream().map(l -> xyz.hustlytasker.portal.pdf.InvoicePdfItem.builder()
                        .description(l.description()).quantity(l.quantity()).unitPrice(l.unitPrice())
                        .amount(l.amount()).discountPercent(l.discountPercent()).groupLabel(l.groupLabel()).build())
                        .toList())
                .title(texts.title())
                .billTo(billToName == null && billTo.address() == null && billTo.email() == null ? null
                        : new xyz.hustlytasker.portal.pdf.IssuedClientSnapshot(billToName, billTo.address(), billTo.email()))
                .dueDateLabel(texts.dueDateLabel())
                .poReference(texts.poReference())
                .discountPercent(totals.discountPercent())
                .discountAmount(totals.discountAmount())
                .taxPercent(totals.taxPercent())
                .taxAmount(totals.taxAmount())
                .depositApplied(d.expectedDeduction())
                .notes(texts.notes())
                .terms(texts.terms())
                .paymentLink(texts.paymentLink())
                .build();
    }

    /**
     * V99 — what the preview computes, shared by the preview's JSON and its PDF.
     *
     * @param issues what create would refuse (see {@code InvoicePreviewResponse.issues}); the figures are computed anyway
     */
    private record Draft(InvoiceSheet.Sheet sheet, List<InvoiceSheet.Issue> issues, BillingProfile billingProfile,
                         Client client, BigDecimal currentBalance, BigDecimal expectedDeduction, BigDecimal totalDue,
                         PayrollPeriodQuery.PeriodState period, String issuerName, List<String> selectedIds) {
    }

    /** D8 — the read-only half of create: same checks, same computation, nothing locked or written. */
    private Draft draft(String callerUserId, String workspaceId, CreateInvoiceRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        // Round B: the period asked must be one of this workspace's (1603) — checked before any task is read.
        PayrollPeriodQuery.PeriodState askedPeriod = askedPeriod(request.getPayrollPeriodId(), workspaceId);
        // Audit 2026-09-12: load task CHỈ trong workspace của đường dẫn — bản cũ findAllById trần trả tiêu đề + giá task
        // của tenant khác cho admin của bất kỳ workspace nào. Id ngoài workspace = "không tìm thấy", như id không tồn tại.
        // Đứng TRƯỚC rejectIfAnyAlreadyInvoiced: câu đếm đó không lọc workspace, để trước là oracle "task lạ đã lập
        // hoá đơn chưa".
        // V99: an invoice of free lines only selects no task — nothing to load, nothing to check.
        List<String> selectedIds = request.getTaskIds() == null ? List.of() : request.getTaskIds();
        List<Task> tasks = selectedIds.isEmpty() ? List.of()
                : orderAs(selectedIds, taskRepository.findAllByIdInAndWorkspaceId(selectedIds, workspaceId));
        if (tasks.size() != selectedIds.stream().distinct().count()) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        rejectIfAnyAlreadyInvoiced(selectedIds);
        // QA R3 VQ-06: an id of a cancelled/archived task sent straight here (the list never offers it) is refused.
        rejectIfAnyNotBillable(selectedIds, workspaceId);
        // Round B (1608): with a period asked, every task must be in it — the same rule create and its claim apply.
        rejectIfAnyOutsidePeriod(selectedIds, workspaceId, askedPeriod);
        PayrollPeriodQuery.PeriodState invoicePeriod = askedPeriod != null ? askedPeriod : sharedPeriod(tasks, workspaceId);

        // Giai đoạn D — scope theo profileId, KHÔNG clientRepository.findById(id) trần: bản gốc rò rỉ
        // depositBalance của một client thuộc profile/workspace KHÁC cho bất kỳ admin nào đoán đúng một
        // clientId nguyên nhỏ (Client.id là serial int, dễ enum) — một IDOR cross-tenant thật, bắt được
        // lúc dựng bảng rule × path (Giai đoạn D) chứ không phải từ diagram. Cùng nguyên tắc "not found"
        // hiện có: client không thuộc profile này thì coi như không tìm thấy, trả về ZERO, không ném lỗi
        // (trường này chỉ là số ước lượng cho admin xem trước, không phải cổng chặn).
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        // V99: what create refuses before it computes anything — an unknown billing profile, a task of another client
        // family — is reported as an issue (create raises the same code), so a preview with no issue means create accepts
        // the sheet (D8). The figures are still computed: neither changes one.
        List<InvoiceSheet.Issue> issues = new java.util.ArrayList<>();
        BillingProfile billingProfile = billingProfileRepository
                .findByIdAndProfileId(request.getBillingProfileId(), profileId).orElse(null);
        if (billingProfile == null) {
            issues.add(new InvoiceSheet.Issue("billingProfileId", ErrorCode.FINANCE_BILLING_PROFILE_NOT_FOUND));
        }
        if (anyOutsideClientFamily(tasks, request.getClientId(), profileId)) {
            issues.add(new InvoiceSheet.Issue("taskIds", ErrorCode.FINANCE_TASK_CLIENT_MISMATCH));
        }

        // Invoice editor (V99): the lines, the figures and the cleaned texts, computed the ONE way create commits them.
        InvoiceSheet.Sheet sheet = InvoiceSheet.compute(request, tasks,
                billingProfile == null ? null : billingProfile.getCurrency(), LocalDateTime.now(clock));
        issues.addAll(sheet.issues());
        if (sheet.texts().invoiceNumber() != null && invoiceRepository.existsByInvoiceNumber(sheet.texts().invoiceNumber())) {
            issues.add(new InvoiceSheet.Issue("invoiceNumber", ErrorCode.FINANCE_INVOICE_NUMBER_TAKEN));
        }

        Client client = clientRepository.findByIdAndProfileId(request.getClientId(), profileId).orElse(null);
        if (client == null) {
            // Final review 2026-10-19: create refuses a client outside this agency (1207) before it writes anything, so the
            // preview names it too (D8). The balance stays ZERO: a foreign client's deposit is never read or shown.
            issues.addFirst(new InvoiceSheet.Issue("clientId", ErrorCode.FINANCE_CLIENT_NOT_FOUND));
        }
        BigDecimal currentBalance = client == null || client.getDepositBalance() == null ? BigDecimal.ZERO
                : client.getDepositBalance();
        // QA R1 VQ-01: cùng công thức createInvoiceRecord sẽ lưu, với số dư HIỆN TẠI (create clamp lại dưới khoá hàng). The cap
        // is the amount payable before the deposit — the subtotal when there is no discount or tax (V99).
        BigDecimal before = sheet.totals().amountBeforeDeposit();
        BigDecimal expectedDeduction = expectedDepositDeduction(request.getRequestedDepositDeduction(), currentBalance, before);
        return new Draft(sheet, List.copyOf(issues), billingProfile, client, currentBalance, expectedDeduction,
                totalDueAfterDeposit(before, expectedDeduction), invoicePeriod, issuerNameOf(profileId), selectedIds);
    }

    @Override
    @Transactional
    public InvoiceResponse createInvoiceRecord(String callerUserId, String workspaceId,
                                                CreateInvoiceRequest request, String idempotencyKey) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Video review R2 (SPEC.md §2.1.5): finance is money — VIEW_MONEY over the workspace, else 1615.
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);

        // V99 — one Create submission is ONE invoice (same rule as Record payment, QA R3 VQ-03): a key this workspace already
        // issued an invoice with answers with that invoice when the body is the same, 1634 when it is not. Looked up right
        // after the access check and before anything is read or locked, so a retry after the first one succeeded never
        // trips over the tasks it claimed.
        String key = PaymentServiceImpl.normalizeKey(idempotencyKey);
        String requestHash = key == null ? null : requestHash(request);
        if (key != null) {
            java.util.Optional<Invoice> issued = invoiceRepository.findByWorkspaceIdAndIdempotencyKey(workspaceId, key);
            if (issued.isPresent()) {
                if (!Objects.equals(issued.get().getRequestHash(), requestHash)) {
                    throw new AppException(ErrorCode.FINANCE_INVOICE_KEY_REUSED);
                }
                Invoice replay = issued.get();
                log.info("finance.invoice.replayed invoiceId={} workspaceId={}", replay.getId(), workspaceId);
                String periodName = replay.getPayrollPeriodId() == null ? null : payrollPeriodQuery
                        .stateOf(replay.getPayrollPeriodId(), workspaceId).map(PayrollPeriodQuery.PeriodState::name)
                        .orElse(null);
                return toResponse(replay, periodName, invoiceItemRepository.findByInvoiceIdIn(List.of(replay.getId())),
                        objectMapper);
            }
        }

        // Round B: an unknown period or another workspace's is 1603, before anything is read or written.
        PayrollPeriodQuery.PeriodState askedPeriod = askedPeriod(request.getPayrollPeriodId(), workspaceId);
        List<String> taskIds = request.getTaskIds() == null ? List.of() : request.getTaskIds();
        // msg#19-20 — pre-check NGOÀI phần claim, fail nhanh trước khi build bất kỳ thứ gì.
        rejectIfAnyAlreadyInvoiced(taskIds);
        // QA R3 VQ-06: same billable rule as the list and the claim — refused before any row or deposit is touched.
        rejectIfAnyNotBillable(taskIds, workspaceId);
        // Round B (1608): with a period asked, every task must be in it — refused before any row or deposit is touched; the
        // claim below applies the same rule again (an id sent straight here, or a task moved meanwhile, is never claimed).
        rejectIfAnyOutsidePeriod(taskIds, workspaceId, askedPeriod);

        String profileId = financeProfileResolver.resolveProfileId(workspaceId);
        // Final review 2026-10-19 (cross-tenant deposit): the client must be one of THIS agency's, checked before anything is
        // read for it or written. Until V99 the task family check covered this implicitly (a foreign client has no family
        // here), but an invoice of free lines selects no task — without this, an admin of agency A could bill agency B's
        // client by id and take its deposit (deductForInvoice locks the client by id alone). Same "not found" for unknown
        // and foreign ids (1207), as everywhere in finance.
        Client client = clientRepository.findByIdAndProfileId(request.getClientId(), profileId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_CLIENT_NOT_FOUND));
        // F17 E: khoá ghi theo gói, tính năng INVOICING, trần hoá đơn/tháng (Studio 5 — hàng tiêu thụ duy nhất, D4a).
        entitlementsService.assertWriteAllowed(profileId);
        entitlementsService.requireFeature(profileId, "INVOICING");
        quotaService.assertCanIssueInvoice(profileId);
        BillingProfile billingProfile = billingProfileRepository
                .findByIdAndProfileId(request.getBillingProfileId(), profileId)
                .orElseThrow(() -> new AppException(ErrorCode.FINANCE_BILLING_PROFILE_NOT_FOUND));

        List<Task> tasks = loadSelectedTasks(taskIds);
        // Giai đoạn D rule×path finding #4, chốt lại Giai đoạn E: taskIds phải thuộc gia đình clientId
        // của request (root + sub-client) — cùng phạm vi getUnbilledTasks/msg#7 (ClientRepository
        // .findPortalScope). Trước bản vá này, một admin (hoặc UI lỗi) có thể gán task của Client X vào
        // hoá đơn của Client Y miễn cả hai cùng workspace và task đang UNBILLED.
        rejectIfAnyOutsideClientFamily(tasks, request.getClientId(), profileId);
        // Round B: the period stamped on the invoice — the one asked, else the one period all its tasks share (else none).
        // When there is one, the claim is bound to it, so the stamp always matches the tasks actually claimed.
        PayrollPeriodQuery.PeriodState invoicePeriod = askedPeriod != null ? askedPeriod : sharedPeriod(tasks, workspaceId);
        LocalDateTime now = LocalDateTime.now(clock);

        // Invoice editor (V99): lines, figures and texts of the sheet — the same computation the preview returned. Every
        // editor error (1628-1633) fires here, before any row or deposit is touched.
        InvoiceSheet.Sheet sheet = InvoiceSheet.compute(request, tasks, billingProfile.getCurrency(), now);
        sheet.requireNoIssues();
        InvoiceSheet.Totals totals = sheet.totals();
        InvoiceSheet.Texts texts = sheet.texts();
        String invoiceNumber = texts.invoiceNumber() == null ? generateInvoiceNumber(now) : texts.invoiceNumber();
        if (texts.invoiceNumber() != null && invoiceRepository.existsByInvoiceNumber(invoiceNumber)) {
            throw AppException.onField(ErrorCode.FINANCE_INVOICE_NUMBER_TAKEN, "invoiceNumber");
        }

        // msg#22 — status LUÔN SENT (D4), không bao giờ để DEFAULT 'DRAFT' của cột tự chạy. totalDue = amount before deposit
        // chỉ là giá trị tạm để có id cho bước claim; được ghi lại thành số đó − cọc thực trừ ngay bên dưới (QA R1 VQ-01).
        Invoice invoice = Invoice.builder()
                .invoiceNumber(invoiceNumber)
                .clientId(request.getClientId())
                .workspaceId(workspaceId)
                .profileId(profileId)
                .createdBy(callerUserId)
                .issueDate(sheet.issueDate())
                .dueDate(request.getDueDate())
                .subtotalAmount(totals.subtotal())
                .depositDeducted(request.getRequestedDepositDeduction())
                .discountPercent(totals.discountPercent())
                .discountAmount(totals.discountAmount())
                .taxPercent(totals.taxPercent())
                .taxAmount(totals.taxAmount())
                .totalDue(totals.amountBeforeDeposit())
                .status(InvoiceStatus.SENT)
                .title(texts.title())
                .dueDateLabel(texts.dueDateLabel())
                .poReference(texts.poReference())
                .notes(texts.notes())
                .terms(texts.terms())
                .paymentLink(texts.paymentLink())
                // QA R3 VQ-07: the issuer is frozen with the bank fields — both PDF routes print it from here. V99: the
                // issuer block and the currency the admin edited on the sheet are frozen in the same snapshot.
                .billingSnapshot(writeBillingSnapshot(billingProfile, issuerNameOf(profileId), texts, sheet.currency()))
                // V99: the BILL TO block as edited (the client's name until now never reached the sheet).
                .clientSnapshot(writeClientSnapshot(client, texts.billTo()))
                .payrollPeriodId(invoicePeriod == null ? null : invoicePeriod.id())
                .idempotencyKey(key)
                .requestHash(requestHash)
                .build();
        try {
            invoice = invoiceRepository.save(invoice);
            // The unique indexes are the arbiters under a race, flushed through the repository (exception translation) so a
            // collision surfaces here, before any task is claimed or any deposit taken: a custom number already used is 1629;
            // a twin submission with the same Idempotency-Key that won is answered by the controller asking again.
            invoiceRepository.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // Final review 2026-10-19: with a key, a number collision may be the TWIN of this very submission (Postgres checks
            // the number index before the key index), so it is not 1629 yet: the violation goes up whole and the controller
            // asks again in a fresh transaction — the key lookup then replays the winner, and a number really taken by
            // another invoice is still 1629 from the pre-check above.
            if (texts.invoiceNumber() != null && key == null && violates(e, InvoiceRepository.NUMBER_INDEX)) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_NUMBER_TAKEN, "invoiceNumber");
            }
            throw e;
        }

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
        List<InvoiceItem> items;
        try {
            // V99: an invoice of free lines only claims nothing (an empty IN list is never sent to the database).
            int claimed = taskIds.isEmpty() ? 0 : invoicePeriod == null
                    ? taskRepository.claimUnbilledTasksForInvoice(taskIds, workspaceId, invoice.getId())
                    : taskRepository.claimUnbilledTasksForInvoiceInPeriod(
                            taskIds, workspaceId, invoice.getId(), invoicePeriod.id());
            if (claimed != taskIds.size()) {
                // QA R3 VQ-06: the claim applies the billable rule too — a task cancelled/archived since the pre-check is
                // named as such, anything else is the concurrent-invoice race it always was. The transaction rolls back.
                rejectIfAnyNotBillable(taskIds, workspaceId);
                // Round B: a task outside the period the admin asked for is named as such (1608). A task that left the
                // period its siblings shared (no period asked) is a concurrent change: 1205, reload and pick again.
                rejectIfAnyOutsidePeriod(taskIds, workspaceId, askedPeriod);
                throw new AppException(ErrorCode.FINANCE_CONCURRENT_INVOICE);
            }

            String invoiceId = invoice.getId();
            items = sheet.lines().stream()
                    .map(l -> InvoiceItem.builder()
                            .invoiceId(invoiceId)
                            .taskId(l.taskId())
                            .description(l.description())
                            .quantity(l.quantity())
                            .unitPrice(l.unitPrice())
                            .discountPercent(l.discountPercent())
                            .amount(l.amount())
                            .sortOrder(l.sortOrder())
                            .groupLabel(l.groupLabel())
                            .build())
                    .toList();
            items = invoiceItemRepository.saveAll(items);

            // msg#26-27 — trừ cọc CLAMP (D5), ghi lại số THỰC trừ (khác depositDeducted = số YÊU CẦU). QA R1 VQ-01: yêu
            // cầu được chặn ở mức số phải trả trước cọc (= subtotal khi không giảm giá/thuế) TRƯỚC khi deductForInvoice
            // clamp theo số dư đã khoá — kết quả đúng bằng expectedDepositDeduction(requested, số dư lúc khoá, payable),
            // cùng công thức preview dùng.
            actualDeducted = clientBillingService.deductForInvoice(
                    request.getClientId(),
                    capRequestAtSubtotal(request.getRequestedDepositDeduction(), totals.amountBeforeDeposit()));
        } catch (org.springframework.dao.ConcurrencyFailureException e) {
            log.warn("finance.invoice.claim_lost_to_deadlock invoiceId={} taskIds={} clientId={}",
                    invoice.getId(), taskIds, request.getClientId(), e);
            throw new AppException(ErrorCode.FINANCE_CONCURRENT_INVOICE);
        }
        if (actualDeducted == null) {
            actualDeducted = BigDecimal.ZERO;
        }
        invoice.setClientDepositDeducted(actualDeducted);
        // QA R1 VQ-01: số phải trả là phần còn lại sau cọc thực trừ, lưu cùng transaction với lượt trừ cọc.
        invoice.setTotalDue(totalDueAfterDeposit(totals.amountBeforeDeposit(), actualDeducted));
        invoice = invoiceRepository.save(invoice);

        // msg#29 — fire-and-forget, best-effort ở cuối transaction (cùng vị trí AuditLogService.record
        // của PayrollPaymentServiceImpl.confirm). Không có địa chỉ ⇒ không gửi, không phải lỗi.
        if (request.getClientEmail() != null && !request.getClientEmail().isBlank()) {
            emailService.sendInvoiceCreatedEmail(request.getClientEmail().trim(), invoice.getInvoiceNumber(),
                    invoice.getTotalDue(), sheet.currency(), agencyBrandService.forProfile(profileId).toMailBrand());
        }

        return toResponse(invoice, invoicePeriod == null ? null : invoicePeriod.name(), items, objectMapper);
    }

    /**
     * V99 — "the same submission" for an Idempotency-Key: SHA-256 (hex) of the request as the API's own mapper writes it
     * (the fields this class knows, in a fixed order). A retry sends the same body, so it hashes the same.
     */
    private String requestHash(CreateInvoiceRequest request) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(objectMapper.writeValueAsString(request).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** True when {@code e} was raised by the named unique index (the message chain carries the constraint name). */
    static boolean violates(Throwable e, String indexName) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(indexName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * V99 — the selected tasks in the order of {@code taskIds} (the sheet's lines follow that order when no {@code items}
     * are sent); none when nothing is selected (an invoice of free lines). Ids that are not tasks are simply absent — the
     * callers' pre-checks ({@code rejectIfAnyAlreadyInvoiced}, the claim count) are what refuse them, as before.
     */
    private List<Task> loadSelectedTasks(List<String> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return List.of();
        }
        return orderAs(taskIds, taskRepository.findAllById(taskIds));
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
        // V99: the lines of every listed invoice, read once and grouped (the admin's list renders and re-downloads them).
        Map<String, List<InvoiceItem>> itemsByInvoice = invoices.isEmpty() ? Map.of()
                : invoiceItemRepository.findByInvoiceIdIn(invoices.stream().map(Invoice::getId).toList()).stream()
                        .collect(Collectors.groupingBy(InvoiceItem::getInvoiceId));
        return invoices.stream()
                .map(i -> toResponse(i, names.get(i.getPayrollPeriodId()), itemsByInvoice.getOrDefault(i.getId(), List.of()),
                        objectMapper))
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
        return toResponse(invoice, periodName, invoiceItemRepository.findByInvoiceIdIn(List.of(invoiceId)), objectMapper);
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
        if (asked == null || taskIds == null || taskIds.isEmpty()) {
            return;
        }
        if (taskRepository.countOutsidePayrollPeriodByIdInAndWorkspaceId(taskIds, workspaceId, asked.id()) > 0) {
            throw new AppException(ErrorCode.FINANCE_TASK_PERIOD_MISMATCH);
        }
    }

    /** V99 — {@code found} in the order of {@code ids} (the sheet's lines follow the selection order); unknown ids skipped. */
    private static List<Task> orderAs(List<String> ids, List<Task> found) {
        Map<String, Task> byId = new HashMap<>();
        found.forEach(t -> byId.putIfAbsent(t.getId(), t));
        List<Task> ordered = new java.util.ArrayList<>(found.size());
        for (String id : ids) {
            Task t = byId.remove(id);
            if (t != null) {
                ordered.add(t);
            }
        }
        return ordered;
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
        if (anyOutsideClientFamily(tasks, clientId, profileId)) {
            throw new AppException(ErrorCode.FINANCE_TASK_CLIENT_MISMATCH);
        }
    }

    /** The rule of {@link #rejectIfAnyOutsideClientFamily}, without throwing (the preview reports it as an issue, V99). */
    private boolean anyOutsideClientFamily(List<Task> tasks, Integer clientId, String profileId) {
        if (tasks.isEmpty()) {
            return false;
        }
        Set<Integer> family = clientRepository.findPortalScope(clientId, profileId).stream()
                .map(Client::getId)
                .collect(Collectors.toSet());
        return tasks.stream()
                .map(Task::getClientId)
                .anyMatch(id -> !family.contains(id));
    }

    /**
     * QA R3 VQ-06 — refuses the whole selection when any task in it (in this workspace) is cancelled or archived. The rule
     * itself lives in ONE place, {@code TaskRepository.BILLABLE_TASK}, shared with the unbilled list and the claim.
     */
    private void rejectIfAnyNotBillable(List<String> taskIds, String workspaceId) {
        if (taskIds == null || taskIds.isEmpty()) {
            return;
        }
        if (taskRepository.countNotBillableByIdInAndWorkspaceId(taskIds, workspaceId) > 0) {
            throw new AppException(ErrorCode.FINANCE_TASK_NOT_BILLABLE);
        }
    }

    private void rejectIfAnyAlreadyInvoiced(List<String> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return;
        }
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
            // V99: the invoice-level discount (0 on every invoice issued before the editor) comes off before the tax.
            owed = owed.min(totalDueAfterDeposit(
                    invoice.getSubtotalAmount().subtract(zeroIfNull(invoice.getDiscountAmount()))
                            .add(zeroIfNull(invoice.getTaxAmount())),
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
    private String writeBillingSnapshot(BillingProfile p, String issuerName, InvoiceSheet.Texts texts, String currency) {
        Map<String, String> snapshot = new HashMap<>();
        // QA R3 VQ-07: the agency issuing the invoice, as named at issue — printed at the top of its PDF on both
        // routes (portal.pdf.IssuedInvoiceSnapshot.ISSUER_NAME), never the live agency profile. Not part of the
        // client's bank whitelist (PortalBillingInfo). V99: the admin may word the issuer block on the sheet (a trading
        // name, an address, a contact email); the agency's own name stays the default.
        InvoiceSheet.Party issuer = texts.issuer();
        snapshot.put(xyz.hustlytasker.portal.pdf.IssuedInvoiceSnapshot.ISSUER_NAME,
                nz(issuer.name() != null ? issuer.name() : issuerName));
        snapshot.put(xyz.hustlytasker.portal.pdf.IssuedInvoiceSnapshot.ISSUER_ADDRESS, nz(issuer.address()));
        snapshot.put(xyz.hustlytasker.portal.pdf.IssuedInvoiceSnapshot.ISSUER_EMAIL, nz(issuer.email()));
        // The bank fields are the billing profile's, never edited per invoice: changing where the money goes is a
        // billing-profile write (Profile ADMIN), not something a sheet can override.
        snapshot.put("beneficiaryName", nz(p.getBeneficiaryName()));
        snapshot.put("bankName", nz(p.getBankName()));
        snapshot.put("accountNumber", nz(p.getAccountNumber()));
        snapshot.put("swiftCode", nz(p.getSwiftCode()));
        snapshot.put("address", nz(p.getAddress()));
        // V99: the currency printed before every figure — the sheet's choice, else the profile's (InvoiceSheet.Sheet.currency).
        snapshot.put("currency", nz(currency));
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (RuntimeException e) {
            log.error("finance.invoice.billing_snapshot_write_failed billingProfileId={}", p.getId(), e);
            throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR);
        }
    }

    /**
     * V99 — the BILL TO block frozen at issue ({@code Invoice.clientSnapshot}, a column F09 mapped; this API never wrote it
     * before): the name as edited on the sheet, else the client's name of the moment (a renamed client keeps the name it was
     * billed under), plus the address and email the admin typed. Read back by {@code portal.pdf.IssuedClientSnapshot}.
     */
    private String writeClientSnapshot(Client client, InvoiceSheet.Party billTo) {
        Integer clientId = client.getId();
        String name = billTo.name() != null ? billTo.name() : client.getName();
        Map<String, String> snapshot = new HashMap<>();
        snapshot.put(xyz.hustlytasker.portal.pdf.IssuedClientSnapshot.NAME, nz(name));
        snapshot.put(xyz.hustlytasker.portal.pdf.IssuedClientSnapshot.ADDRESS, nz(billTo.address()));
        snapshot.put(xyz.hustlytasker.portal.pdf.IssuedClientSnapshot.EMAIL, nz(billTo.email()));
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (RuntimeException e) {
            log.error("finance.invoice.client_snapshot_write_failed clientId={}", clientId, e);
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

    private static InvoicePreviewResponse.PreviewItem toPreviewItem(InvoiceSheet.Line l) {
        return InvoicePreviewResponse.PreviewItem.builder()
                .taskId(l.taskId())
                .description(l.description())
                .quantity(l.quantity())
                .unitPrice(l.unitPrice())
                .discountPercent(l.discountPercent())
                .amount(l.amount())
                .sortOrder(l.sortOrder())
                .groupLabel(l.groupLabel())
                .build();
    }

    /**
     * The admin's view of an invoice with its lines (V99). The issuer, the currency and the BILL TO block are read from the
     * two snapshots frozen at issue through the same readers the portal and the PDF use ({@code IssuedInvoiceSnapshot},
     * {@code IssuedClientSnapshot}), so the three surfaces can never disagree. Static, so the mapping has no hidden state.
     */
    static InvoiceResponse toResponse(Invoice i, String periodName, List<InvoiceItem> items, ObjectMapper objectMapper) {
        xyz.hustlytasker.portal.pdf.IssuedInvoiceSnapshot billing =
                xyz.hustlytasker.portal.pdf.IssuedInvoiceSnapshot.read(i.getBillingSnapshot(), objectMapper);
        xyz.hustlytasker.portal.pdf.IssuedClientSnapshot client =
                xyz.hustlytasker.portal.pdf.IssuedClientSnapshot.read(i.getClientSnapshot(), objectMapper);
        List<InvoiceItem> ordered = items == null ? List.of() : items.stream()
                .sorted(java.util.Comparator.comparing((InvoiceItem it) -> it.getSortOrder() == null ? 0 : it.getSortOrder())
                        .thenComparing(it -> nz(it.getId())))
                .toList();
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
                .title(i.getTitle())
                .dueDateLabel(i.getDueDateLabel())
                .poReference(i.getPoReference())
                .notes(i.getNotes())
                .terms(i.getTerms())
                .paymentLink(i.getPaymentLink())
                .discountPercent(i.getDiscountPercent())
                .discountAmount(i.getDiscountAmount())
                .taxPercent(i.getTaxPercent())
                .taxAmount(i.getTaxAmount())
                .depositApplied(xyz.hustlytasker.portal.pdf.InvoiceFigures.printedDeposit(i.getSubtotalAmount(),
                        i.getDiscountAmount(), i.getTaxAmount(), i.getClientDepositDeducted(), i.getTotalDue()))
                .currency(billing.billing() == null ? null : billing.billing().currency())
                .currencyScale(xyz.hustlytasker.portal.pdf.InvoiceFigures.scaleOf(
                        billing.billing() == null ? null : billing.billing().currency()))
                .billTo(client == null ? null : InvoiceResponse.PartyResponse.builder()
                        .name(client.name()).address(client.address()).email(client.email()).build())
                .issuer(InvoiceResponse.PartyResponse.builder()
                        .name(billing.issuerName()).address(billing.issuerAddress()).email(billing.issuerEmail()).build())
                .items(ordered.stream().map(it -> InvoiceResponse.InvoiceItemResponse.builder()
                        .id(it.getId())
                        .taskId(it.getTaskId())
                        .description(it.getDescription())
                        .quantity(it.getQuantity())
                        .unitPrice(it.getUnitPrice())
                        .discountPercent(it.getDiscountPercent())
                        .amount(it.getAmount())
                        .sortOrder(it.getSortOrder())
                        .groupLabel(it.getGroupLabel())
                        .build()).toList())
                .build();
    }
}
