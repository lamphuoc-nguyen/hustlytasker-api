package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.ConfirmPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.payroll.util.PayrollCycleResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.time.Clock;
import java.time.LocalDateTime;

/** Cluster 3 (msg#30-40, confirm) + Cluster 4 (msg#41-47, revert). */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayrollPaymentServiceImpl implements PayrollPaymentService {

    private final WorkspaceAccessService workspaceAccessService;
    private final PayrollCycleResolver payrollCycleResolver;
    private final PayrollRepository payrollRepository;
    private final PayrollLockRepository payrollLockRepository;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final EntitlementsService entitlementsService;
    private final ProfileAccessService profileAccessService;
    private final WorkspaceMemberRepository workspaceMemberRepository;

    @Override
    @Transactional
    public PayrollResponse confirm(String callerUserId, String workspaceId, ConfirmPaymentRequest request) {
        // msg#32-34
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        // msg#35
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): ĐỌC bảng lương vốn đòi Profile ADMIN (PayrollQueryServiceImpl) mà GHI chỉ đòi Workspace ADMIN —
        // một ADMIN workspace tự đánh dấu dòng lương của mình PAID. Nay ghi cùng trục với đọc. Đứng sau guard workspace (chống dò id).
        profileAccessService.verifyAccess(callerUserId, workspace.getProfileId(), ProfileRole.ADMIN);
        // AF A2.2 (OPEN_ITEMS N44 (2)(3)): trước bản vá chỉ calculate có gate — xác nhận/hoàn thanh toán lương là đường GHI
        // của tính năng PAYROLL_FULL, cùng khuôn PayrollBonusServiceImpl.calculate (khoá ghi rồi tới gate tính năng).
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "PAYROLL_FULL");
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        // msg#36 — "phải unlock qua Hoàn tác bonus trước".
        requireCycleNotLocked(cycle, workspaceId);

        // msg#37 — D4: the only cross-field money validation in the whole feature.
        if (request.getTotalAmount().compareTo(request.getBaseSalary().add(request.getBonus())) != 0) {
            throw new AppException(ErrorCode.PAYROLL_AMOUNT_INVALID);
        }

        // AF B2 (OPEN_ITEMS N46 (3)): người nhận phải là thành viên workspace — trước bản vá một userId bất kỳ ghi được dòng PAID.
        if (!workspaceMemberRepository.existsByUserIdAndWorkspaceId(request.getUserId(), workspaceId)) {
            throw new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND);
        }

        // msg#38 — upsert by unique key (userId, month, year, workspaceId).
        LocalDateTime now = LocalDateTime.now(clock);
        Payroll payroll = payrollRepository
                .findByUserIdAndMonthAndYearAndWorkspaceId(request.getUserId(), cycle.month(), cycle.year(), workspaceId)
                .orElseGet(() -> Payroll.builder()
                        .userId(request.getUserId())
                        .month(cycle.month())
                        .year(cycle.year())
                        .workspaceId(workspaceId)
                        .profileId(workspace.getProfileId())
                        .build());
        payroll.setBaseSalary(request.getBaseSalary());
        payroll.setBonus(request.getBonus());
        payroll.setTotalAmount(request.getTotalAmount());
        payroll.setStatus(Payroll.STATUS_PAID);
        payroll.setPaidAt(now);
        payroll = payrollRepository.save(payroll);

        // msg#39 — renamed away from the diagram's "payroll.locked" (D3 sub-finding: this doesn't touch
        // PayrollLock at all).
        // P7 F1 — best-effort: audit hỏng KHÔNG được kéo theo rollback nghiệp vụ. Khối try/catch này chỉ
        // có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy lúc flush, sau khi catch
        // đã đóng. Bỏ REQUIRES_NEW đi thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
            "payroll.payment_confirmed", "Payroll", payroll.getId());
        } catch (RuntimeException e) {
            log.warn("payroll.payment.audit_write_failed action=confirmed", e);
        }

        // msg#40
        return PayrollResponse.fromEntity(payroll);
    }

    @Override
    @Transactional
    public void revert(String callerUserId, String workspaceId, String targetUserId) {
        // msg#41-42 — signature takes only (userId, workspaceId); cycle is NEVER taken from the client.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        // msg#43 — "PayrollLock của cycle THẬT", resolved from the workspace, not a client-supplied month/year.
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): cùng luật confirm — hoàn thanh toán là ghi bảng lương, đòi Profile ADMIN.
        profileAccessService.verifyAccess(callerUserId, workspace.getProfileId(), ProfileRole.ADMIN);
        // AF A2.2 (OPEN_ITEMS N44 (2)(3)): trước bản vá chỉ calculate có gate — xác nhận/hoàn thanh toán lương là đường GHI
        // của tính năng PAYROLL_FULL, cùng khuôn PayrollBonusServiceImpl.calculate (khoá ghi rồi tới gate tính năng).
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "PAYROLL_FULL");
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        // msg#44 — "chống gian lận inflate bonus".
        requireCycleNotLocked(cycle, workspaceId);

        // msg#45
        Payroll payroll = payrollRepository
                .findByUserIdAndMonthAndYearAndWorkspaceId(targetUserId, cycle.month(), cycle.year(), workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PAYMENT_NOT_FOUND));

        // msg#46 — hard delete, absence = UNPAID (state diagram §4).
        String payrollId = payroll.getId();
        payrollRepository.delete(payroll);

        // msg#46 audit — renamed away from the diagram's "payroll.unlocked" (same D3 sub-finding as confirm).
        // P7 F1 — TRẦN, không bọc. Luật ở javadoc AuditLogService, cả hai vế đúng ở đây:
        // (a) msg#46 xoá CỨNG hàng Payroll và "vắng mặt = UNPAID" (state diagram §4), nên nếu dòng audit
        //     mất thì không còn gì trong dữ liệu phân biệt "chưa từng trả" với "đã trả rồi huỷ" — khác
        //     confirm() ngay trên, nơi hàng Payroll ở lại với status PAID + paidAt và tự kể chuyện.
        // (b) method này CÓ @Transactional, nên ném thật sự rollback được lệnh delete vừa chạy.
        // Đổi từ best-effort sang trần ngày 2026-09-03 khi luật được viết ra; xem HISTORY §13.16.
        auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                "payroll.payment_reverted", "Payroll", payrollId);
    }

    private void requireCycleNotLocked(PayrollCycleResolver.Cycle cycle, String workspaceId) {
        payrollLockRepository.findByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId)
                .filter(lock -> Boolean.TRUE.equals(lock.getIsLocked()))
                .ifPresent(lock -> {
                    throw new AppException(ErrorCode.PAYROLL_CYCLE_LOCKED);
                });
    }
}
