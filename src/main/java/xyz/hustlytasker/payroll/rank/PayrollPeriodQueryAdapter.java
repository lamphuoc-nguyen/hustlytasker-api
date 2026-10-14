package xyz.hustlytasker.payroll.rank;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

/**
 * Payroll period round A — the only implementation of {@link PayrollPeriodQuery}, on the side that owns {@code PayrollPeriod}.
 * Same pattern as {@link PayrollCycleGateQueryAdapter}; see the port's javadoc.
 */
@Component
@RequiredArgsConstructor
public class PayrollPeriodQueryAdapter implements PayrollPeriodQuery {

    private final PayrollPeriodRepository payrollPeriodRepository;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;

    @Override
    public Optional<String> newestOpenPeriodId(String workspaceId) {
        if (workspaceId == null) {
            return Optional.empty();
        }
        return payrollPeriodRepository
                .findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(workspaceId, EnumSet.of(PayrollPeriodStatus.OPEN))
                .map(PayrollPeriod::getId);
    }

    @Override
    public Optional<PeriodState> stateOf(String periodId, String workspaceId) {
        if (periodId == null || workspaceId == null) {
            return Optional.empty();
        }
        return payrollPeriodRepository.findByIdAndWorkspaceId(periodId, workspaceId)
                .map(period -> new PeriodState(period.getId(), period.getName(), toPortStatus(period.getStatus())));
    }

    @Override
    public List<PeriodRef> listPeriods(String workspaceId) {
        if (workspaceId == null) {
            return List.of();
        }
        return payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(workspaceId).stream()
                .map(period -> new PeriodRef(period.getId(), period.getName(), toPortStatus(period.getStatus())))
                .toList();
    }

    @Override
    public boolean snapshotHolds(String periodId, String taskId) {
        if (periodId == null || taskId == null) {
            return false;
        }
        return payrollPeriodItemRepository.findByTaskIdAndKind(taskId, PayrollPeriodItemKind.TASK)
                .map(item -> periodId.equals(item.getPayrollPeriodId()))
                .orElse(false);
    }

    static PeriodStatus toPortStatus(PayrollPeriodStatus status) {
        return switch (status) {
            case OPEN -> PeriodStatus.OPEN;
            case LOCKED -> PeriodStatus.LOCKED;
            case CLOSED -> PeriodStatus.CLOSED;
        };
    }
}
