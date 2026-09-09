package xyz.hustlytasker.billing.service;

import java.time.LocalDateTime;
import java.util.Collection;

/** Port do {@code finance} implement: số hoá đơn ĐÃ PHÁT HÀNH (không DRAFT) có {@code issueDate} trong [from, to). */
public interface InvoiceUsagePort {

    long countIssuedBetween(Collection<String> workspaceIds, LocalDateTime from, LocalDateTime to);
}
