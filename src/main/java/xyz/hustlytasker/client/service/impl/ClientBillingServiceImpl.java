package xyz.hustlytasker.client.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientBillingService;

import java.math.BigDecimal;

/**
 * F14 D2 — implementation duy nhất của {@link ClientBillingService}. Xem javadoc interface cho hợp đồng
 * transaction ({@code Propagation.REQUIRED}, join transaction của caller).
 */
@Service
@RequiredArgsConstructor
public class ClientBillingServiceImpl implements ClientBillingService {

    private final ClientRepository clientRepository;

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public BigDecimal deductForInvoice(Integer clientId, BigDecimal requested) {
        // Khoá row TRƯỚC khi tính — D2: hai admin invoice cùng lúc cho cùng khách không được đọc cùng
        // một số dư cũ. Khoá tự nhả khi transaction hiện tại (của caller) commit/rollback.
        BigDecimal current = clientRepository.lockDepositBalanceForUpdate(clientId);
        if (current == null) {
            current = BigDecimal.ZERO;
        }
        // D5: actual = max(0, min(requested, currentBalance)) — floor 0, không bao giờ âm.
        BigDecimal actual = requested.min(current).max(BigDecimal.ZERO);
        if (actual.signum() > 0) {
            clientRepository.decrementDepositBalance(clientId, actual);
        }
        return actual;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void refund(Integer clientId, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            return;
        }
        clientRepository.incrementDepositBalance(clientId, amount);
    }
}
