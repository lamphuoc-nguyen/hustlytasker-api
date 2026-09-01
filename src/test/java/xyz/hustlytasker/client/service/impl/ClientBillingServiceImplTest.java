package xyz.hustlytasker.client.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.client.repository.ClientRepository;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F14 D2/D5 Giai đoạn D — pure Mockito. {@link ClientBillingServiceImpl} is the SOLE writer of
 * {@code Client.depositBalance}; this pins the exact clamp arithmetic D5 settled on
 * ({@code actual = max(0, min(requested, currentBalance))}) and the "write only when actual > 0" guard
 * that keeps a zero-amount UPDATE from ever being issued. The row-lock (`FOR UPDATE`) itself can't be
 * exercised without real Postgres concurrency — see the deposit-clamp-race Testcontainers test for that.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientBillingServiceImplTest {

    private static final Integer CLIENT_ID = 1;

    @Mock private ClientRepository clientRepository;

    private ClientBillingServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ClientBillingServiceImpl(clientRepository);
    }

    // ---- deductForInvoice (D5 clamp) --------------------------------------------------------------

    @Test
    void deductForInvoice_requestedBelowBalance_deductsRequestedInFull() {
        when(clientRepository.lockDepositBalanceForUpdate(CLIENT_ID)).thenReturn(BigDecimal.valueOf(100));

        BigDecimal actual = service.deductForInvoice(CLIENT_ID, BigDecimal.valueOf(30));

        assertEquals(0, BigDecimal.valueOf(30).compareTo(actual));
        verify(clientRepository).decrementDepositBalance(CLIENT_ID, BigDecimal.valueOf(30));
    }

    // D5's core formula — requested exceeds balance -> clamp to the balance, not the request.
    @Test
    void deductForInvoice_requestedAboveBalance_clampsToCurrentBalance() {
        when(clientRepository.lockDepositBalanceForUpdate(CLIENT_ID)).thenReturn(BigDecimal.valueOf(12));

        BigDecimal actual = service.deductForInvoice(CLIENT_ID, BigDecimal.valueOf(50));

        assertEquals(0, BigDecimal.valueOf(12).compareTo(actual), "must clamp to the balance, not the requested amount");
        verify(clientRepository).decrementDepositBalance(CLIENT_ID, BigDecimal.valueOf(12));
    }

    @Test
    void deductForInvoice_requestedEqualsBalance_deductsExactly() {
        when(clientRepository.lockDepositBalanceForUpdate(CLIENT_ID)).thenReturn(BigDecimal.valueOf(25));

        BigDecimal actual = service.deductForInvoice(CLIENT_ID, BigDecimal.valueOf(25));

        assertEquals(0, BigDecimal.valueOf(25).compareTo(actual));
        verify(clientRepository).decrementDepositBalance(CLIENT_ID, BigDecimal.valueOf(25));
    }

    // D5 floor — a zero balance clamps to zero, never goes negative.
    @Test
    void deductForInvoice_zeroBalance_clampsToZeroAndNeverWrites() {
        when(clientRepository.lockDepositBalanceForUpdate(CLIENT_ID)).thenReturn(BigDecimal.ZERO);

        BigDecimal actual = service.deductForInvoice(CLIENT_ID, BigDecimal.valueOf(50));

        assertEquals(0, BigDecimal.ZERO.compareTo(actual));
        verify(clientRepository, never()).decrementDepositBalance(anyInt(), any());
    }

    // Native query returning null (e.g. an edge-case read) is treated as zero, not NPE.
    @Test
    void deductForInvoice_nullBalanceFromLock_treatedAsZero() {
        when(clientRepository.lockDepositBalanceForUpdate(CLIENT_ID)).thenReturn(null);

        BigDecimal actual = service.deductForInvoice(CLIENT_ID, BigDecimal.valueOf(50));

        assertEquals(0, BigDecimal.ZERO.compareTo(actual));
        verify(clientRepository, never()).decrementDepositBalance(anyInt(), any());
    }

    @Test
    void deductForInvoice_zeroRequested_deductsNothingAndNeverWrites() {
        when(clientRepository.lockDepositBalanceForUpdate(CLIENT_ID)).thenReturn(BigDecimal.valueOf(100));

        BigDecimal actual = service.deductForInvoice(CLIENT_ID, BigDecimal.ZERO);

        assertEquals(0, BigDecimal.ZERO.compareTo(actual));
        verify(clientRepository, never()).decrementDepositBalance(anyInt(), any());
    }

    // ---- refund (D3/D5 void path) ------------------------------------------------------------------

    @Test
    void refund_nullAmount_isNoOp() {
        service.refund(CLIENT_ID, null);
        verifyNoInteractions(clientRepository);
    }

    @Test
    void refund_zeroAmount_isNoOp() {
        service.refund(CLIENT_ID, BigDecimal.ZERO);
        verify(clientRepository, never()).incrementDepositBalance(anyInt(), any());
    }

    @Test
    void refund_negativeAmount_isNoOp() {
        service.refund(CLIENT_ID, BigDecimal.valueOf(-5));
        verify(clientRepository, never()).incrementDepositBalance(anyInt(), any());
    }

    @Test
    void refund_positiveAmount_incrementsByExactAmount() {
        service.refund(CLIENT_ID, BigDecimal.valueOf(42));
        verify(clientRepository).incrementDepositBalance(CLIENT_ID, BigDecimal.valueOf(42));
    }
}
