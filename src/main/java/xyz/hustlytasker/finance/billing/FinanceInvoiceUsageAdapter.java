package xyz.hustlytasker.finance.billing;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.InvoiceUsagePort;
import xyz.hustlytasker.finance.repository.InvoiceRepository;

import java.time.LocalDateTime;
import java.util.Collection;

/** F17 E — hàng tiêu thụ duy nhất (D4a): hoá đơn đã phát hành trong tháng dương lịch. */
@Component
@RequiredArgsConstructor
public class FinanceInvoiceUsageAdapter implements InvoiceUsagePort {

    private final InvoiceRepository invoiceRepository;

    @Override
    public long countIssuedBetween(Collection<String> workspaceIds, LocalDateTime from, LocalDateTime to) {
        return workspaceIds.isEmpty() ? 0
                : invoiceRepository.countIssuedBetween(workspaceIds, from, to, xyz.hustlytasker.finance.entity.InvoiceStatus.DRAFT);
    }
}
