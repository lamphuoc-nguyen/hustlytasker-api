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
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.finance.util.FinanceProfileResolver;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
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
 * lệch khỏi đọc mặc định của state diagram (xem {@link #rejectIfAlreadyPaid}).
 *
 * <p><b>D8 rule×path finding #4 (Giai đoạn E):</b> {@code createInvoiceRecord} từ chối {@code taskIds} không
 * thuộc gia đình {@code clientId} của request (xem {@link #rejectIfAnyOutsideClientFamily}).
 *
 * <p><b>{@code totalDue = subtotalAmount} luôn</b> (quyết định trong plan Giai đoạn C, không phải đoán):
 * msg#22 tạo invoice TRƯỚC khi số cọc clamp thật (msg#26) được biết, và msg#27 chỉ ghi lại
 * {@code clientDepositDeducted}, KHÔNG bao giờ ghi lại {@code totalDue} — nếu {@code totalDue} phụ thuộc số
 * clamp thì msg#27 đã phải cập nhật nó, mà không message nào làm vậy. Khấu trừ cọc là một hiệu ứng sổ sách
 * lên {@code Client.depositBalance}, tách biệt với số tiền in trên chứng từ.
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

    @Override
    public List<UnbilledTaskResponse> getUnbilledTasks(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = financeProfileResolver.resolveProfileId(workspaceId);

        // msg#7 — gia đình client (root + sub-client), đúng phạm vi ClientRepository.findPortalScope (F09 B5).
        List<Integer> clientIds = clientRepository.findPortalScope(clientId, profileId).stream()
                .map(Client::getId)
                .toList();
        if (clientIds.isEmpty()) {
            // IN () không hợp lệ ở một số provider — cùng phòng vệ PortalSnapshotServiceImpl.build.
            return List.of();
        }

        return taskRepository.findUnbilledTasksByWorkspaceIdAndClientIdIn(workspaceId, clientIds).stream()
                .map(InvoiceServiceImpl::toUnbilledTaskResponse)
                .toList();
    }

    @Override
    public InvoicePreviewResponse calculateInvoicePreview(String callerUserId, String workspaceId,
                                                            CreateInvoiceRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // Audit 2026-09-12: load task CHỈ trong workspace của đường dẫn — bản cũ findAllById trần trả tiêu đề + giá task
        // của tenant khác cho admin của bất kỳ workspace nào. Id ngoài workspace = "không tìm thấy", như id không tồn tại.
        // Đứng TRƯỚC rejectIfAnyAlreadyInvoiced: câu đếm đó không lọc workspace, để trước là oracle "task lạ đã lập
        // hoá đơn chưa".
        List<Task> tasks = taskRepository.findAllByIdInAndWorkspaceId(request.getTaskIds(), workspaceId);
        if (tasks.size() != request.getTaskIds().stream().distinct().count()) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        rejectIfAnyAlreadyInvoiced(request.getTaskIds());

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

        return InvoicePreviewResponse.builder()
                .items(tasks.stream().map(InvoiceServiceImpl::toPreviewItem).toList())
                .subtotalAmount(subtotal)
                .requestedDepositDeduction(request.getRequestedDepositDeduction())
                .currentDepositBalance(currentBalance)
                .totalDue(subtotal)
                .build();
    }

    @Override
    @Transactional
    public InvoiceResponse createInvoiceRecord(String callerUserId, String workspaceId,
                                                CreateInvoiceRequest request) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        // msg#19-20 — pre-check NGOÀI phần claim, fail nhanh trước khi build bất kỳ thứ gì.
        rejectIfAnyAlreadyInvoiced(request.getTaskIds());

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
        BigDecimal subtotal = subtotalOf(tasks);
        LocalDateTime now = LocalDateTime.now(clock);

        // msg#22 — status LUÔN SENT (D4), không bao giờ để DEFAULT 'DRAFT' của cột tự chạy.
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
                .billingSnapshot(writeBillingSnapshot(billingProfile))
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
            int claimed = taskRepository.claimUnbilledTasksForInvoice(
                    request.getTaskIds(), workspaceId, invoice.getId());
            if (claimed != request.getTaskIds().size()) {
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

            // msg#26-27 — trừ cọc CLAMP (D5), ghi lại số THỰC trừ (khác depositDeducted = số YÊU CẦU).
            actualDeducted = clientBillingService.deductForInvoice(
                    request.getClientId(), request.getRequestedDepositDeduction());
        } catch (org.springframework.dao.ConcurrencyFailureException e) {
            log.warn("finance.invoice.claim_lost_to_deadlock invoiceId={} taskIds={} clientId={}",
                    invoice.getId(), request.getTaskIds(), request.getClientId(), e);
            throw new AppException(ErrorCode.FINANCE_CONCURRENT_INVOICE);
        }
        invoice.setClientDepositDeducted(actualDeducted);
        invoice = invoiceRepository.save(invoice);

        // msg#29 — fire-and-forget, best-effort ở cuối transaction (cùng vị trí AuditLogService.record
        // của PayrollPaymentServiceImpl.confirm). Không có địa chỉ ⇒ không gửi, không phải lỗi.
        if (request.getClientEmail() != null && !request.getClientEmail().isBlank()) {
            emailService.sendInvoiceCreatedEmail(request.getClientEmail(), invoice.getInvoiceNumber(),
                    invoice.getTotalDue(), billingProfile.getCurrency(),
                    agencyBrandService.forProfile(profileId).toMailBrand());
        }

        return toResponse(invoice);
    }

    @Override
    /** AF A3 allowlist (Q-AF-7 = (b)): danh sách hoá đơn là dữ liệu người dùng cần lấy về khi gói LOCKED — IgnoringLock. */
    public List<InvoiceResponse> getClientInvoices(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccessIgnoringLock(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        return invoiceRepository.findByWorkspaceIdAndClientIdOrderByIssueDateDesc(workspaceId, clientId).stream()
                .map(InvoiceServiceImpl::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public InvoiceResponse voidInvoice(String callerUserId, String workspaceId, String invoiceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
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
        // được ghi (msg#52, best-effort) SAU fast pre-check nhưng TRƯỚC khi request này giành được lock.
        rejectIfAlreadyPaid(invoice);

        taskRepository.reverseInvoicedTasksForInvoice(invoiceId, workspaceId);
        clientBillingService.refund(invoice.getClientId(), invoice.getClientDepositDeducted());
        invoice.setStatus(InvoiceStatus.VOID);
        invoice = invoiceRepository.save(invoice);

        return toResponse(invoice);
    }

    // ---- helpers ---------------------------------------------------------------------------------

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

    private static BigDecimal subtotalOf(List<Task> tasks) {
        return tasks.stream()
                .map(Task::getJobPriceUSD)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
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
    private String writeBillingSnapshot(BillingProfile p) {
        Map<String, String> snapshot = Map.of(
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

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static UnbilledTaskResponse toUnbilledTaskResponse(Task t) {
        return UnbilledTaskResponse.builder()
                .id(t.getId())
                .title(t.getTitle())
                .clientId(t.getClientId())
                .jobPriceUSD(t.getJobPriceUSD())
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

    private static InvoiceResponse toResponse(Invoice i) {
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
                .build();
    }
}
